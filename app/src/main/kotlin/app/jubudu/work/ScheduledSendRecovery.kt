package app.jubudu.work

import app.jubudu.di.ApplicationScope
import app.jubudu.notification.MessageNotifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Re-arms every pending schedule and deals with delayed sends that came due
 * while the phone was off or the app was stopped (F20): within the grace
 * period they go out, later ones become FAILED with a Retry (see
 * [MessageScheduler.rearmAll]) and the user gets ONE "message not sent"
 * notification per message. Runs after boot, on a clock or time-zone change,
 * and at every app start - a force-stop clears the alarms and no boot
 * broadcast follows, so the app start is the only moment to catch up.
 */
@Singleton
class ScheduledSendRecovery
    @Inject
    constructor(
        private val messageScheduler: MessageScheduler,
        private val messageNotifier: MessageNotifier,
        @ApplicationScope private val applicationScope: CoroutineScope,
    ) {
        /** Fire-and-forget variant for [android.app.Application.onCreate]. */
        fun onAppStart() {
            applicationScope.launch { recover() }
        }

        suspend fun recover(nowMs: Long = System.currentTimeMillis()) {
            messageScheduler.rearmAll(nowMs).forEach { message ->
                messageNotifier.notifySendFailure(message.sender, message.threadId, message.id)
            }
        }
    }
