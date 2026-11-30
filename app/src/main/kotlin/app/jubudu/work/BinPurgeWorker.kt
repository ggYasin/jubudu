package app.jubudu.work

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import app.jubudu.data.prefs.SettingsRepository
import app.jubudu.data.repository.MessageRepository
import app.jubudu.data.repository.TombstonePruner
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.flow.first

/**
 * Daily purge of recycle-bin entries older than the chosen retention
 * (Settings > Messages > "Keep deleted messages for"). Goes through the
 * repository's keep-provider hard delete: tombstones are written and the
 * phone's own copy is never deleted, whatever the delete guard says.
 */
@HiltWorker
class BinPurgeWorker
    @AssistedInject
    constructor(
        @Assisted appContext: Context,
        @Assisted params: WorkerParameters,
        private val messageRepository: MessageRepository,
        private val settingsRepository: SettingsRepository,
        private val tombstonePruner: TombstonePruner,
    ) : CoroutineWorker(appContext, params) {
        override suspend fun doWork(): Result {
            // Maintenance: forget tombstones whose provider row is gone (bounded per run).
            runCatching { tombstonePruner.prune() }
            val cutoff = settingsRepository.binRetention.first().cutoffMs(System.currentTimeMillis()) ?: return Result.success()
            messageRepository.purgeExpiredBin(cutoff)
            return Result.success()
        }

        companion object {
            const val WORK_NAME = "bin_purge"
        }
    }
