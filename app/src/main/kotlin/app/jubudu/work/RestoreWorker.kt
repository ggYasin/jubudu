package app.jubudu.work

import android.app.Notification
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.jubudu.R
import app.jubudu.data.backup.restore.BackupFileKind
import app.jubudu.data.backup.restore.RestoreCoordinator
import app.jubudu.data.backup.restore.RestoreLauncher
import app.jubudu.data.backup.restore.RestoreRejectedException
import app.jubudu.data.backup.restore.RestoreReport
import app.jubudu.data.backup.restore.RestoreRequest
import app.jubudu.data.backup.restore.RestoreSource
import app.jubudu.data.backup.restore.XmlBackupRestorer
import app.jubudu.diagnostics.Diag
import app.jubudu.notification.Channels
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * Runs ONE restore as unique expedited work with a progress notification (a foreground service where the system
 * asks for it, like [BackupWorker]), so leaving the screen, locking the phone or the app going to the background does
 * not stop it. The result goes to [RestoreCoordinator], which the restore screen shows. A restore only adds, so a
 * stop at any moment leaves a valid state and running it again adds the rest.
 */
@HiltWorker
class RestoreWorker
    @AssistedInject
    constructor(
        @Assisted appContext: Context,
        @Assisted params: WorkerParameters,
        private val restorer: XmlBackupRestorer,
        private val coordinator: RestoreCoordinator,
        private val sources: RestoreSourceFactory,
    ) : CoroutineWorker(appContext, params) {
        override suspend fun doWork(): Result {
            val request = requestOf(inputData)
            // The screen already marked it started; a work restarted by the system after the process died did not.
            coordinator.tryBegin(request.label)
            Channels.ensureCreated(applicationContext)
            val notifications = NotificationManagerCompat.from(applicationContext)
            var foreground = false
            var last: RestoreReport? = null
            return try {
                val source = sources.create(request)
                val report =
                    restorer.restore(source) { p ->
                        last = p.report
                        coordinator.progress(p.done, p.total, p.report)
                        if (!foreground) {
                            foreground = true
                            goForeground()
                        }
                        notifyQuietly(notifications, progressNotification(p.done, p.total))
                    }
                coordinator.finish(report)
                notifyQuietly(notifications, doneNotification(report))
                Result.success()
            } catch (e: CancellationException) {
                withContext(NonCancellable) { last?.let { coordinator.finish(it.copy(cancelled = true)) } ?: coordinator.fail(null) }
                throw e
            } catch (e: RestoreRejectedException) {
                Diag.w(TAG, "restore refused", e)
                coordinator.fail(e.message)
                Result.failure()
            } catch (e: Exception) {
                Diag.e(TAG, "restore failed", e)
                coordinator.fail(null)
                Result.failure()
            } finally {
                notifications.cancel(PROGRESS_ID)
            }
        }

        private suspend fun goForeground() {
            try {
                setForeground(getForegroundInfo())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Diag.w(TAG, "could not go foreground, continuing without", e)
            }
        }

        override suspend fun getForegroundInfo(): ForegroundInfo {
            Channels.ensureCreated(applicationContext)
            val notification = progressNotification(0, 0)
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ForegroundInfo(PROGRESS_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                ForegroundInfo(PROGRESS_ID, notification)
            }
        }

        private fun notifyQuietly(
            manager: NotificationManagerCompat,
            notification: Notification,
        ) {
            try {
                manager.notify(if (notification.flags and Notification.FLAG_ONGOING_EVENT != 0) PROGRESS_ID else DONE_ID, notification)
            } catch (_: SecurityException) {
                // POST_NOTIFICATIONS not granted; the screen shows the progress.
            }
        }

        private fun progressNotification(
            done: Int,
            total: Int,
        ): Notification =
            NotificationCompat
                .Builder(applicationContext, Channels.SYNC)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(applicationContext.getString(R.string.restore_notification_title))
                .setContentText(applicationContext.getString(R.string.backup_progress_text, done, total.coerceAtLeast(0)))
                .setProgress(total.coerceAtLeast(0), done, total <= 0)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .addAction(
                    0,
                    applicationContext.getString(R.string.restore_cancel),
                    WorkManager.getInstance(applicationContext).createCancelPendingIntent(id),
                ).build()

        private fun doneNotification(report: RestoreReport): Notification =
            NotificationCompat
                .Builder(applicationContext, Channels.SYNC)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(applicationContext.getString(R.string.restore_done_title))
                .setContentText(applicationContext.getString(R.string.restore_notification_done, report.added))
                .setAutoCancel(true)
                .build()

        companion object {
            const val WORK_NAME = "restore"
            private const val TAG = "RestoreWorker"
            private const val PROGRESS_ID = 70_011
            private const val DONE_ID = 70_012

            private const val K_LABEL = "label"
            private const val K_KIND = "kind"
            private const val K_TREE = "tree"
            private const val K_MAIN_NAME = "mainName"
            private const val K_MAIN_URI = "mainUri"
            private const val K_EXTRAS_NAME = "extrasName"
            private const val K_EXTRAS_URI = "extrasUri"
            private const val K_DATA_NAME = "dataName"
            private const val K_DATA_URI = "dataUri"

            fun inputOf(r: RestoreRequest): Data =
                Data
                    .Builder()
                    .putString(K_LABEL, r.label)
                    .putString(K_KIND, r.kind.name)
                    .putString(K_TREE, r.treeUri)
                    .putString(K_MAIN_NAME, r.mainName)
                    .putString(K_MAIN_URI, r.mainUri)
                    .putString(K_EXTRAS_NAME, r.extrasName)
                    .putString(K_EXTRAS_URI, r.extrasUri)
                    .putString(K_DATA_NAME, r.dataName)
                    .putString(K_DATA_URI, r.dataUri)
                    .build()

            fun requestOf(d: Data) =
                RestoreRequest(
                    label = d.getString(K_LABEL) ?: "backup",
                    kind = runCatching { BackupFileKind.valueOf(d.getString(K_KIND).orEmpty()) }.getOrDefault(BackupFileKind.UNKNOWN),
                    treeUri = d.getString(K_TREE),
                    mainName = d.getString(K_MAIN_NAME),
                    mainUri = d.getString(K_MAIN_URI),
                    extrasName = d.getString(K_EXTRAS_NAME),
                    extrasUri = d.getString(K_EXTRAS_URI),
                    dataName = d.getString(K_DATA_NAME),
                    dataUri = d.getString(K_DATA_URI),
                )
        }
    }

/** Starts [RestoreWorker] as unique expedited work, once at a time. */
class WorkManagerRestoreLauncher
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val coordinator: RestoreCoordinator,
    ) : RestoreLauncher {
        override fun start(request: RestoreRequest): Boolean {
            if (!coordinator.tryBegin(request.label)) return false
            val work =
                OneTimeWorkRequestBuilder<RestoreWorker>()
                    .setInputData(RestoreWorker.inputOf(request))
                    .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                    .build()
            WorkManager.getInstance(context).enqueueUniqueWork(RestoreWorker.WORK_NAME, ExistingWorkPolicy.KEEP, work)
            return true
        }
    }
