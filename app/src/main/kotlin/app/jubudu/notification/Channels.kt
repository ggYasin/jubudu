package app.jubudu.notification

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import app.jubudu.R

/** Notification channel ids and one-shot channel registration. */
object Channels {
    const val OTP = "otp"
    const val MESSAGES = "messages"

    /**
     * Channel ids of earlier versions. Spam and Promotions used to have their own channels, created blocked,
     * which made "notification: on" show nothing and left two competing controls in system settings. Both
     * are deleted at start-up; the in-app category setting decides, and messages go to [MESSAGES] or [QUIET].
     */
    private val LEGACY = listOf("promotions", "promotions_v2", "spam")

    /**
     * Messages the categorizer could not place (Category.UNKNOWN). Created
     * ENABLED: an unknown sender is often a real person
     * texting from a number that is not in contacts, and shipping this
     * blocked would reproduce the silence this channel exists to fix.
     */
    const val UNKNOWN = "unknown_senders"

    /** Messages of a category the owner set to "silent" (F26): a quiet entry in the shade, no sound, no pop-up. */
    const val QUIET = "quiet_messages"

    const val TRANSACTIONS = "transactions"
    const val SECURITY = "security"
    const val SUMMARY = "summary"
    const val SYNC = "sync"

    /** Creates all channels; safe to call repeatedly. No-op before Android O. */
    fun ensureCreated(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        LEGACY.forEach { manager.deleteNotificationChannel(it) }
        manager.createNotificationChannels(
            listOf(
                // HIGH importance so OTPs show as heads-up notifications.
                // PRIVATE lockscreen visibility keeps the code itself off the
                // lockscreen (the notification also carries a digit-free
                // public version).
                NotificationChannel(
                    OTP,
                    context.getString(R.string.channel_otp),
                    NotificationManager.IMPORTANCE_HIGH,
                ).apply {
                    description = context.getString(R.string.channel_otp_desc)
                    lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                },
                NotificationChannel(
                    MESSAGES,
                    context.getString(R.string.channel_messages),
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply { description = context.getString(R.string.channel_messages_desc) },
                // DEFAULT (audible), not LOW: what lands in UNKNOWN is
                // whatever the rules could NOT identify - spam the rules do
                // recognize already routes to Promotions (blocked) or
                // Security - so an unknown message is disproportionately
                // likely to be a real person outside the user's contacts.
                // Missing a human's text costs more than an occasional spam
                // ping, and because this is its own channel, one tap in
                // system settings demotes it to silent (LOW) for users who
                // disagree. Created UNBLOCKED on purpose - see [UNKNOWN].
                NotificationChannel(
                    UNKNOWN,
                    context.getString(R.string.channel_unknown),
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply { description = context.getString(R.string.channel_unknown_desc) },
                NotificationChannel(
                    QUIET,
                    context.getString(R.string.channel_quiet),
                    NotificationManager.IMPORTANCE_LOW,
                ).apply { description = context.getString(R.string.channel_quiet_desc) },
                // DEFAULT (not HIGH) on purpose: parsed transaction alerts
                // are informative, not urgent, and must not heads-up.
                NotificationChannel(
                    TRANSACTIONS,
                    context.getString(R.string.channel_transactions),
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply { description = context.getString(R.string.channel_transactions_desc) },
                NotificationChannel(
                    SECURITY,
                    context.getString(R.string.channel_security),
                    NotificationManager.IMPORTANCE_HIGH,
                ).apply { description = context.getString(R.string.channel_security_desc) },
                NotificationChannel(
                    SUMMARY,
                    context.getString(R.string.channel_summary),
                    NotificationManager.IMPORTANCE_LOW,
                ).apply { description = context.getString(R.string.channel_summary_desc) },
                NotificationChannel(
                    SYNC,
                    context.getString(R.string.channel_sync),
                    NotificationManager.IMPORTANCE_LOW,
                ).apply { description = context.getString(R.string.channel_sync_desc) },
            ),
        )
    }
}
