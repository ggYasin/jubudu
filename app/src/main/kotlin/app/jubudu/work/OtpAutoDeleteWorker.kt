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
            // Only codes since the last run's cutoff: a code the user restored
            // from the bin has a timestamp below the watermark and is never
            // picked again.
            val last = settingsRepository.otpAutoDeleteLastCutoff.first()
            val stale = messageDao.idsOlderThanSince(Category.OTP, last, cutoff)
            if (stale.isNotEmpty()) {
                // Automatic path: to the recycle bin when it is on (restorable
                // until the retention ends), a hard delete otherwise - and in
                // both cases the phone's own copy is left alone whatever the
                // delete guard says. The repository tombstones the kept
                // provider rows so the catch-up import cannot bring a code back.
                messageRepository.autoDeleteMessages(stale, toBin = settingsRepository.recycleBinEnabled.first())
            }
            // After the commit; never moves back (a wider policy must not make
            // restored codes eligible again).
            if (cutoff > last) settingsRepository.setOtpAutoDeleteLastCutoff(cutoff)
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
