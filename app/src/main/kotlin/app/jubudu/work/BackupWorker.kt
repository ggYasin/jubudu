package app.jubudu.work

import android.app.Notification
import android.content.Context
import android.text.format.Formatter
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.net.toUri
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.jubudu.R
import app.jubudu.data.backup.BackupExportException
import app.jubudu.data.backup.BackupFailure
import app.jubudu.data.backup.BackupFileNames
import app.jubudu.data.backup.BackupOptions
import app.jubudu.data.backup.BackupOutcome
import app.jubudu.data.backup.SettingsBackupManager
import app.jubudu.data.backup.XmlBackupExporter
import app.jubudu.data.prefs.SettingsRepository
import app.jubudu.diagnostics.Diag
import app.jubudu.notification.Channels
import app.jubudu.ui.common.BackupFrequency
import app.jubudu.ui.common.LastBackupStatus
import app.jubudu.ui.common.UiPrefs
import app.jubudu.ui.settings.backupFailureText
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import java.util.concurrent.TimeUnit

/**
 * Local message backup into the directory the user chose via SAF (a persisted
 * `ACTION_OPEN_DOCUMENT_TREE` grant), used by BOTH paths:
 *
 * - scheduled (periodic, constraints: battery not low, storage not low): the XML backup
 *   `jubudu-sms-<yyyyMMddHHmmss>.xml` plus its `.jubudu-extras.jsonl` side file
 *   ([XmlBackupExporter]) and, as before, the settings backup
 *   `jubudu-backup-settings-<yyyyMMddHHmm>.json` ([SettingsBackupManager]);
 * - manual ("Back up now", [enqueueManual]): the XML backup only, expedited, without the
 *   frequency checks.
 *
 * The exporter is atomic (temporary names, read-back verification, rename), so a failed run
 * leaves the older backups untouched and no half file. The settings of the export (backups to
 * keep, attachments, bin) are read from [SettingsRepository] at the start of the run.
 * Old `jubudu-backup-messages-*.json` files of earlier versions are no longer written and no
 * longer pruned; restore still reads them.
 *
 * Progress is a low-importance notification (foreground for the expedited manual run, like
 * [InitialSyncWorker]) with a Cancel action; the result is a final notification with the counts
 * or the reason, and is stored as the "Last backup" status shown in Settings.
 *
 * Nothing is uploaded anywhere. The frequency setting cannot reach DAILY/WEEKLY without a
 * granted directory (Settings gates it), so a missing uri here means the grant was lost: the
 * run fails and raises the directory-error flag that Settings surfaces as a "choose the folder
 * again" warning.
 *
 * The scheduled backup honors the OTP auto-delete policy: OTP messages older than the retention
 * cutoff are left out, so a restore cannot bring back OTPs the retention policy deleted.
 */
@HiltWorker
class BackupWorker
    @AssistedInject
    constructor(
        @Assisted appContext: Context,
        @Assisted params: WorkerParameters,
        private val exporter: XmlBackupExporter,
        private val settingsBackupManager: SettingsBackupManager,
        private val uiPrefs: UiPrefs,
        private val settingsRepository: SettingsRepository,
        private val documentStoreFactory: BackupDocumentStore.Factory,
    ) : CoroutineWorker(appContext, params) {
        private val manual: Boolean get() = inputData.getBoolean(INPUT_MANUAL, false)

        override suspend fun doWork(): Result {
            val now = System.currentTimeMillis()
            if (!manual) {
                val frequency = uiPrefs.backupFrequency.first()
                if (frequency == BackupFrequency.OFF) {
                    // The user turned automatic backups off: produce nothing and
                    // cancel the periodic schedule (defense in depth for schedules
                    // enqueued before the setting was read, e.g. at boot).
                    WorkManager.getInstance(applicationContext).cancelUniqueWork(WORK_NAME)
                    return Result.success()
                }
                if (frequency == BackupFrequency.WEEKLY &&
                    now - uiPrefs.lastAutoBackupMs.first() < WEEKLY_MIN_AGE_MS
                ) {
                    return Result.success()
                }
            }

            val treeUri = uiPrefs.backupDirectoryUri.first()?.toUri()
            if (treeUri == null) {
                // Settings never lets DAILY/WEEKLY activate without a granted
                // directory, so reaching here means the grant was lost.
                uiPrefs.setBackupDirectoryError(true)
                recordFailure(now, BackupFailure.FOLDER_UNAVAILABLE)
                return Result.failure()
            }
            return runBackup(documentStoreFactory.create(treeUri), now)
        }

        /** The whole run against an already opened [store] (also the seam the tests use). */
        internal suspend fun runBackup(
            store: BackupDocumentStore,
            now: Long,
        ): Result {
            Channels.ensureCreated(applicationContext)
            val notifications = NotificationManagerCompat.from(applicationContext)
            val otpCutoffMs =
                if (manual) null else OtpAutoDeleteWorker.cutoffFor(settingsRepository.otpAutoDeletePolicy.first(), now)
            val options =
                BackupOptions(
                    includeAttachments = settingsRepository.backupIncludeAttachments.first(),
                    includeBin = settingsRepository.backupIncludeBin.first(),
                    nowMs = now,
                    otpCutoffMs = otpCutoffMs,
                )
            var foreground = false
            try {
                val outcome =
                    exporter.export(store, options, settingsRepository.backupKeep.first()) { done, total ->
                        if (manual && !foreground) {
                            foreground = true
                            runCatching { setForeground(getForegroundInfo()) }
                        }
                        notifyQuietly(notifications, PROGRESS_NOTIFICATION_ID, progressNotification(done, total))
                    }
                if (!manual) writeSettingsBackup(store, now)
                uiPrefs.setBackupDirectoryError(false)
                if (!manual) uiPrefs.setLastAutoBackupMs(now)
                uiPrefs.setLastBackupStatus(
                    LastBackupStatus(outcome.finishedAtMs, outcome.messages, outcome.sizeBytes, outcome.verified, null),
                )
                Diag.i(TAG, "backup finished")
                notifyQuietly(notifications, NOTIFICATION_ID, resultNotification(outcome))
                return Result.success()
            } catch (e: CancellationException) {
                // Stopped by the user (Cancel) or by the system: the exporter removed its temporary files.
                notifications.cancel(NOTIFICATION_ID)
                throw e
            } catch (e: BackupExportException) {
                Diag.w(TAG, "backup failed", e)
                if (e.failure == BackupFailure.FOLDER_UNAVAILABLE) uiPrefs.setBackupDirectoryError(true)
                recordFailure(now, e.failure)
                notifyQuietly(notifications, NOTIFICATION_ID, failureNotification(e.failure))
                // A scheduled run retries a couple of times for transient trouble; a lost folder is final.
                val retry = !manual && e.failure != BackupFailure.FOLDER_UNAVAILABLE && runAttemptCount < MAX_ATTEMPTS
                return if (retry) Result.retry() else Result.failure()
            } catch (e: Exception) {
                Diag.w(TAG, "backup failed unexpectedly", e)
                recordFailure(now, BackupFailure.WRITE_FAILED)
                notifyQuietly(notifications, NOTIFICATION_ID, failureNotification(BackupFailure.WRITE_FAILED))
                return if (!manual && runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.failure()
            } finally {
                notifications.cancel(PROGRESS_NOTIFICATION_ID)
            }
        }

        private suspend fun recordFailure(
            now: Long,
            failure: BackupFailure,
        ) {
            uiPrefs.setLastBackupStatus(LastBackupStatus(now, 0, 0L, false, failure.name))
        }

        /** The separate settings-and-rules backup, as before: a stable-pattern JSON file, newest three kept. */
        private suspend fun writeSettingsBackup(
            store: BackupDocumentStore,
            now: Long,
        ) {
            try {
                val out = store.openForWrite(BackupFileNames.autoSettings(now))
                if (out == null) {
                    Diag.w(TAG, "settings backup skipped: no document")
                    return
                }
                out.use { settingsBackupManager.exportTo(it) }
                val names = store.listFileNames()
                names
                    .filter { BackupFileNames.matches(BackupFileNames.AUTO_SETTINGS_PREFIX, it) }
                    .sortedDescending() // timestamp suffix: lexicographic == chronological
                    .drop(KEEP_PER_KIND)
                    .forEach { store.delete(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Diag.w(TAG, "settings backup failed", e)
            }
        }

        /** Used by WorkManager when it runs this expedited job as a foreground service. */
        override suspend fun getForegroundInfo(): ForegroundInfo {
            Channels.ensureCreated(applicationContext)
            return ForegroundInfo(PROGRESS_NOTIFICATION_ID, progressNotification(0, 0))
        }

        private fun notifyQuietly(
            manager: NotificationManagerCompat,
            id: Int,
            notification: Notification,
        ) {
            try {
                manager.notify(id, notification)
            } catch (_: SecurityException) {
                // POST_NOTIFICATIONS not granted; the Settings row shows the result.
            }
        }

        private fun progressNotification(
            done: Int,
            total: Int,
        ): Notification =
            NotificationCompat
                .Builder(applicationContext, Channels.SYNC)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(applicationContext.getString(R.string.backup_progress_title))
                .setContentText(applicationContext.getString(R.string.backup_progress_text, done, total))
                .setProgress(total, done, total == 0)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .addAction(
                    0,
                    applicationContext.getString(R.string.backup_cancel),
                    WorkManager.getInstance(applicationContext).createCancelPendingIntent(id),
                ).build()

        private fun resultNotification(outcome: BackupOutcome): Notification {
            val size = Formatter.formatShortFileSize(applicationContext, outcome.sizeBytes)
            var text = applicationContext.getString(R.string.backup_done_text, outcome.messages, size)
            if (outcome.missingAttachments > 0) {
                text += " " + applicationContext.getString(R.string.backup_done_missing, outcome.missingAttachments)
            }
            return NotificationCompat
                .Builder(applicationContext, Channels.SYNC)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(applicationContext.getString(R.string.backup_done_title))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .build()
        }

        private fun failureNotification(failure: BackupFailure): Notification {
            val reason = applicationContext.getString(backupFailureText(failure.name))
            val text = applicationContext.getString(R.string.backup_failed_text, reason)
            return NotificationCompat
                .Builder(applicationContext, Channels.SYNC)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(applicationContext.getString(R.string.backup_failed_title))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .build()
        }

        companion object {
            const val WORK_NAME = "periodic_backup"
            const val MANUAL_WORK_NAME = "manual_backup"
            const val INPUT_MANUAL = "manual"

            /** Settings backups retained after a successful scheduled run. */
            const val KEEP_PER_KIND = 3
            private const val TAG = "BackupWorker"
            private const val NOTIFICATION_ID = 70_003
            private const val PROGRESS_NOTIFICATION_ID = 70_002
            private const val MAX_ATTEMPTS = 3

            /** WEEKLY runs skip the export while the last one is younger than ~6.5 days. */
            private val WEEKLY_MIN_AGE_MS = TimeUnit.HOURS.toMillis(6 * 24 + 12)

            /** Scheduled backups wait for a phone that is neither low on battery nor on storage. */
            fun scheduledConstraints(): Constraints =
                Constraints
                    .Builder()
                    .setRequiresBatteryNotLow(true)
                    .setRequiresStorageNotLow(true)
                    .build()

            /** The "Back up now" request: expedited, no constraints, never retried. */
            fun manualRequest(): OneTimeWorkRequest =
                OneTimeWorkRequestBuilder<BackupWorker>()
                    .setInputData(Data.Builder().putBoolean(INPUT_MANUAL, true).build())
                    .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                    .build()

            /** Starts a manual backup unless one is already running. */
            fun enqueueManual(workManager: WorkManager) {
                workManager.enqueueUniqueWork(MANUAL_WORK_NAME, ExistingWorkPolicy.KEEP, manualRequest())
            }

            /**
             * Applies the user's backup frequency to the WorkManager schedule:
             * OFF cancels the periodic work outright; DAILY/WEEKLY (re-)enqueue
             * the daily check (WEEKLY throttles inside [doWork]).
             */
            fun applyFrequency(
                context: Context,
                frequency: BackupFrequency,
            ) {
                val workManager = WorkManager.getInstance(context)
                when (frequency) {
                    BackupFrequency.OFF -> {
                        workManager.cancelUniqueWork(WORK_NAME)
                    }

                    BackupFrequency.DAILY, BackupFrequency.WEEKLY -> {
                        workManager.enqueueUniquePeriodicWork(
                            WORK_NAME,
                            ExistingPeriodicWorkPolicy.UPDATE,
                            PeriodicWorkRequestBuilder<BackupWorker>(24, TimeUnit.HOURS)
                                .setConstraints(scheduledConstraints())
                                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES)
                                .build(),
                        )
                    }
                }
            }
        }
    }
