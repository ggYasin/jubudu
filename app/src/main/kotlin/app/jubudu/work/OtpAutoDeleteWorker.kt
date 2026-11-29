package app.jubudu.work

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import app.jubudu.data.db.MessageDao
import app.jubudu.data.prefs.SettingsRepository
import app.jubudu.data.repository.MessageRepository
import app.jubudu.domain.model.Category
import app.jubudu.domain.model.OtpAutoDeletePolicy
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.flow.first
import java.util.concurrent.TimeUnit

/**
 * Periodically deletes OTP messages older than the user's retention policy
 * (24 hours / 3 days / 7 days / 1 month / 3 months / never).
 */
@HiltWorker
class OtpAutoDeleteWorker
    @AssistedInject
    constructor(
        @Assisted appContext: Context,
        @Assisted params: WorkerParameters,
        private val messageDao: MessageDao,
        private val messageRepository: MessageRepository,
        private val settingsRepository: SettingsRepository,
    ) : CoroutineWorker(appContext, params) {
        override suspend fun doWork(): Result {
            val policy = settingsRepository.otpAutoDeletePolicy.first()
            val cutoff = cutoffFor(policy, System.currentTimeMillis()) ?: return Result.success()
            val stale = messageDao.messagesOlderThan(Category.OTP, cutoff)
            if (stale.isNotEmpty()) {
                // Through the repository: its hard delete also tombstones the
                // provider rows the delete guard keeps, so the catch-up import
                // cannot bring an auto-deleted code back.
                messageRepository.deleteMessages(stale.map { it.id })
            }
            return Result.success()
        }

        companion object {
            const val WORK_NAME = "otp_auto_delete"

            /**
             * Timestamp before which OTP messages should be deleted, or null
             * when the policy is [OtpAutoDeletePolicy.NEVER].
             */
            fun cutoffFor(
                policy: OtpAutoDeletePolicy,
                nowMs: Long,
            ): Long? =
                when (policy) {
                    OtpAutoDeletePolicy.NEVER -> null
                    OtpAutoDeletePolicy.HOURS_24 -> nowMs - TimeUnit.HOURS.toMillis(24)
                    OtpAutoDeletePolicy.DAYS_3 -> nowMs - TimeUnit.DAYS.toMillis(3)
                    OtpAutoDeletePolicy.DAYS_7 -> nowMs - TimeUnit.DAYS.toMillis(7)
                    OtpAutoDeletePolicy.MONTH_1 -> nowMs - TimeUnit.DAYS.toMillis(30)
                    OtpAutoDeletePolicy.MONTHS_3 -> nowMs - TimeUnit.DAYS.toMillis(90)
                }
        }
    }
