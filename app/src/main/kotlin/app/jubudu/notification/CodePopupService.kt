package app.jubudu.notification

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.jubudu.R
import app.jubudu.domain.delivery.CodePopupCard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/**
 * Hosts the code popup overlay for as long as the card is on screen, so a process that would be
 * killed right after the SMS broadcast keeps running (F7). Stops itself when the card is gone.
 */
class CodePopupService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var overlay: CodePopupOverlay? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        Channels.ensureCreated(this)
        val notification: Notification =
            NotificationCompat
                .Builder(this, Channels.SYNC)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(getString(R.string.code_popup_service_title))
                .setPriority(NotificationCompat.PRIORITY_MIN)
                .setOngoing(true)
                .build()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (_: RuntimeException) {
            // The platform refused the foreground start: show the card anyway while the process lives.
        }
        val card = intent?.toCard()
        if (card == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        val shown =
            overlay ?: CodePopupOverlay(this, scope).also {
                it.onClosed = { stopSelf() }
                overlay = it
            }
        shown.show(card)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun Intent.toCard(): CodePopupCard? {
        val code = getStringExtra(EXTRA_CODE) ?: return null
        return CodePopupCard(
            messageId = getLongExtra(EXTRA_MESSAGE_ID, 0L),
            threadId = getLongExtra(EXTRA_THREAD_ID, 0L),
            sender = getStringExtra(EXTRA_SENDER).orEmpty(),
            code = code,
        )
    }

    companion object {
        private const val NOTIFICATION_ID = 7203
        private const val EXTRA_MESSAGE_ID = "message_id"
        private const val EXTRA_THREAD_ID = "thread_id"
        private const val EXTRA_SENDER = "sender"
        private const val EXTRA_CODE = "code"

        fun intent(
            context: Context,
            card: CodePopupCard,
        ): Intent =
            Intent(context, CodePopupService::class.java)
                .putExtra(EXTRA_MESSAGE_ID, card.messageId)
                .putExtra(EXTRA_THREAD_ID, card.threadId)
                .putExtra(EXTRA_SENDER, card.sender)
                .putExtra(EXTRA_CODE, card.code)
    }
}

/** Shows the card through [CodePopupService]; falls back to the direct overlay when the service cannot start. */
class ServiceCodePopupPresenter(
    private val context: Context,
    private val direct: CodePopupPresenter,
) : CodePopupPresenter {
    override fun canShow(): Boolean = direct.canShow()

    override fun show(card: CodePopupCard) {
        try {
            ContextCompat.startForegroundService(context, CodePopupService.intent(context, card))
        } catch (_: RuntimeException) {
            direct.show(card)
        }
    }
}
