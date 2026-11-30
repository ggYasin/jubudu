package app.jubudu.work

import android.app.Notification
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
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
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.jubudu.R
import app.jubudu.data.backup.BackupDataFile
import app.jubudu.data.backup.BackupExportException
import app.jubudu.data.backup.BackupFailure
import app.jubudu.data.backup.BackupFileNames
import app.jubudu.data.backup.BackupOptions
import app.jubudu.data.backup.BackupOutcome
import app.jubudu.data.backup.SettingsBackupManager
import app.jubudu.data.backup.XmlBackupExporter
import app.jubudu.data.backup.restore.DataOperationLock
import app.jubudu.data.prefs.SettingsRepository
import app.jubudu.diagnostics.Diag
import app.jubudu.domain.model.BackupKeep
import app.jubudu.notification.Channels
import app.jubudu.ui.common.BackupFrequency
import app.jubudu.ui.common.LastBackupStatus
import app.jubudu.ui.common.UiPrefs
import app.jubudu.ui.settings.backupFailureText
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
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
 * Old `jubudu-backup-messages-*.json` files of earlier versions are no longer written (Restore still reads them).
 * Every run also writes the small `jubudu-data-<yyyyMMddHHmm>.json` ([BackupDataFile]: accounts, transactions,
 * reminders and pinned chats, no messages) next to the XML, because the XML and the extras do not carry
 * them. XML + extras + data file are pruned as one backup set. A failed data-file step keeps the verified
 * XML and is reported as LEGACY_JSON_FAILED (the name is kept: it is stored in the status).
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
        private val dataFile: BackupDataFile,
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

            if (!manual) {
                val streak = uiPrefs.backupInterruptStreak()
                if (streak >= MAX_INTERRUPTS) {
                    // The system stopped this run three times: wait for the next schedule, then try again.
                    uiPrefs.setBackupInterrupts(0, 0L)
                    return Result.success()
                }
                if (streak > 0 && now - uiPrefs.backupInterruptedAtMs() < interruptBackoffMs(streak)) return Result.retry()
            }

            val treeUri = uiPrefs.backupDirectoryUri.first()?.toUri()
            if (treeUri == null) {
                // Settings never lets DAILY/WEEKLY activate without a granted
                // directory, so reaching here means the grant was lost.
                uiPrefs.setBackupDirectoryError(true)
                recordFailure(now, BackupFailure.FOLDER_UNAVAILABLE, uiPrefs.lastBackupStatus.first())
                return Result.failure()
            }
            return runBackup(documentStoreFactory.create(treeUri), now)
        }

        /** The whole run against an already opened [store] (also the seam the tests use). */
        internal suspend fun runBackup(
            store: BackupDocumentStore,
            now: Long,
        ): Result {
            // A restore is running: a backup now would capture half of it. Run later.
            if (!DataOperationLock.tryAcquireShared(DataOperationLock.Kind.BACKUP)) {
                Diag.i(TAG, "backup waits for a restore")
                return Result.retry()
            }
            try {
                return runBackupLocked(store, now)
            } finally {
                DataOperationLock.releaseShared(DataOperationLock.Kind.BACKUP)
            }
        }

        private suspend fun runBackupLocked(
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
            val prior = uiPrefs.lastBackupStatus.first()
            try {
                val outcome =
                    exporter.export(store, options, settingsRepository.backupKeep.first()) { done, total ->
                        if (manual && !foreground) {
                            foreground = true
                            goForeground()
                        }
                        notifyQuietly(notifications, PROGRESS_NOTIFICATION_ID, progressNotification(done, total))
                    }
                val keep = settingsRepository.backupKeep.first()
                val legacyOk = writeDataFile(store, outcome.fileName, keep, now)
                if (!manual) writeSettingsBackup(store, now)
                uiPrefs.setBackupDirectoryError(false)
                if (!manual) uiPrefs.setLastAutoBackupMs(now)
                uiPrefs.setBackupInterrupts(0, 0L)
                uiPrefs.setLastBackupStatus(
                    LastBackupStatus(
                        atMs = outcome.finishedAtMs,
                        messages = outcome.messages,
                        sizeBytes = outcome.sizeBytes,
                        verified = outcome.verified,
                        error = if (legacyOk) null else BackupFailure.LEGACY_JSON_FAILED.name,
                        lastSuccessAtMs = outcome.finishedAtMs,
                        lastSuccessMessages = outcome.messages,
                        missingAttachments = outcome.missingAttachments,
                        skippedScheduled = outcome.skippedScheduled,
                        legacyJsonWritten = legacyOk,
                    ),
                )
                Diag.i(TAG, "backup finished")
                notifyQuietly(notifications, NOTIFICATION_ID, resultNotification(outcome, legacyOk))
                return Result.success()
            } catch (e: CancellationException) {
                // Stopped by the user (Cancel) or by the system: the exporter removed its temporary files.
                notifications.cancel(NOTIFICATION_ID)
                if (isStopped) {
                    withContext(NonCancellable) { if (!cancelledByUser()) recordInterrupted(now, prior) }
                }
                throw e
            } catch (e: BackupExportException) {
                Diag.w(TAG, "backup failed", e)
                if (e.failure == BackupFailure.FOLDER_UNAVAILABLE) uiPrefs.setBackupDirectoryError(true)
                recordFailure(now, e.failure, prior)
                notifyQuietly(notifications, NOTIFICATION_ID, failureNotification(e.failure))
                // A scheduled run retries a couple of times for transient trouble; a lost folder is final.
                val retry = !manual && e.failure != BackupFailure.FOLDER_UNAVAILABLE && runAttemptCount < MAX_ATTEMPTS
                return if (retry) Result.retry() else Result.failure()
            } catch (e: Exception) {
                Diag.w(TAG, "backup failed unexpectedly", e)
                recordFailure(now, BackupFailure.WRITE_FAILED, prior)
                notifyQuietly(notifications, NOTIFICATION_ID, failureNotification(BackupFailure.WRITE_FAILED))
                return if (!manual && runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.failure()
            } finally {
                notifications.cancel(PROGRESS_NOTIFICATION_ID)
            }
        }

        /** A failed run: the error is shown, and the last SUCCESS (time, messages) stays visible. */
        private suspend fun recordFailure(
            now: Long,
            failure: BackupFailure,
            prior: LastBackupStatus?,
        ) {
            val success = successOf(prior)
            uiPrefs.setLastBackupStatus(
                LastBackupStatus(
                    atMs = now,
                    messages = 0,
                    sizeBytes = 0L,
                    verified = false,
                    error = failure.name,
                    lastSuccessAtMs = success?.first,
                    lastSuccessMessages = success?.second ?: 0,
                ),
            )
        }

        /** True when the work was cancelled through WorkManager (the Cancel action), not stopped by the system. */
        private suspend fun cancelledByUser(): Boolean =
            runCatching {
                val info = WorkManager.getInstance(applicationContext).getWorkInfoByIdFlow(id).first()
                info?.state == WorkInfo.State.CANCELLED
            }.getOrDefault(false)

        /** The system stopped the run: say so, keep the last success, and count it for the bounded retry. */
        private suspend fun recordInterrupted(
            now: Long,
            prior: LastBackupStatus?,
        ) {
            recordFailure(now, BackupFailure.INTERRUPTED, prior)
            if (!manual) uiPrefs.setBackupInterrupts(uiPrefs.backupInterruptStreak() + 1, now)
            Diag.w(TAG, "backup stopped by the system")
        }

        private fun successOf(prior: LastBackupStatus?): Pair<Long, Int>? =
            when {
                prior == null -> null
                prior.lastSuccessAtMs != null -> prior.lastSuccessAtMs to prior.lastSuccessMessages
                prior.error == null -> prior.atMs to prior.messages
                else -> null
            }

        /**
         * The data file next to the XML (accounts, transactions, reminders, pins). Written under a temporary
         * name and renamed; the sets of XML, extras and data file are pruned to [keep] together.
         * Returns false when it failed (the XML stays).
         */
        private suspend fun writeDataFile(
            store: BackupDocumentStore,
            xmlName: String,
            keep: BackupKeep,
            now: Long,
        ): Boolean {
            val finalName = BackupFileNames.dataFor(xmlName)
            val tmpName = finalName + BackupFileNames.TEMP_SUFFIX
            var ok = false
            try {
                store.listFileNames().filter(BackupFileNames::isDataTemp).forEach { store.delete(it) }
                val out = store.openForWrite(tmpName, "application/json") ?: return false
                out.use { dataFile.write(it, now) }
                // Two backups in the same minute share the name: the newer one replaces the older one.
                if (finalName in store.listFileNames()) store.delete(finalName)
                ok = store.rename(tmpName, finalName)
                if (ok) pruneDataFiles(store, keep, finalName)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Diag.w(TAG, "data file failed", e)
            } finally {
                if (!ok) withContext(NonCancellable) { store.delete(tmpName) }
            }
            return ok
        }

        private fun pruneDataFiles(
            store: BackupDocumentStore,
            keep: BackupKeep,
            protect: String,
        ) {
            val limit = keep.count ?: return
            store
                .listFileNames()
                .filter { BackupFileNames.matches(BackupFileNames.DATA_PREFIX, it) }
                .sortedDescending()
                .drop(limit)
                .filter { it != protect }
                .forEach { store.delete(it) }
        }

        /** Promotes the expedited manual run to a foreground service; a refusal (background-start limits) is not fatal. */
        private suspend fun goForeground() {
            try {
                setForeground(getForegroundInfo())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Diag.w(TAG, "could not go foreground, continuing without", e)
            }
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
            val notification = progressNotification(0, 0)
            // Android 14+ refuses a foreground service without a type; the manifest declares dataSync for WorkManager's service.
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ForegroundInfo(PROGRESS_NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                ForegroundInfo(PROGRESS_NOTIFICATION_ID, notification)
            }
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

        private fun resultNotification(
            outcome: BackupOutcome,
            legacyOk: Boolean,
        ): Notification {
            val size = Formatter.formatShortFileSize(applicationContext, outcome.sizeBytes)
            var text = applicationContext.getString(R.string.backup_done_text, outcome.messages, size)
            if (outcome.missingAttachments > 0) {
                text += " " + applicationContext.getString(R.string.backup_done_missing, outcome.missingAttachments)
            }
            text +=
                " " +
                applicationContext.getString(if (legacyOk) R.string.backup_done_legacy else R.string.backup_legacy_failed_text)
            val title = if (legacyOk) R.string.backup_done_title else R.string.backup_partial_title
            return NotificationCompat
                .Builder(applicationContext, Channels.SYNC)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(applicationContext.getString(title))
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

            /** System stops of the scheduled run in a row before it waits for the next schedule. */
            private const val MAX_INTERRUPTS = 3

            /** Minimum wait after the Nth stop: 30 minutes, doubling. */
            private fun interruptBackoffMs(streak: Int): Long = TimeUnit.MINUTES.toMillis(30L shl (streak - 1).coerceAtMost(6))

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
