package app.jubudu.notification

import android.Manifest
import android.app.KeyguardManager
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import app.jubudu.data.db.MessageEntity
import app.jubudu.data.prefs.SettingsRepository
import app.jubudu.diagnostics.Diag
import app.jubudu.diagnostics.DiagField.Companion.id
import app.jubudu.domain.delivery.CodeNotificationStyle
import app.jubudu.domain.delivery.ContactStatus
import app.jubudu.domain.model.CodeArrivalMode
import app.jubudu.domain.model.NotificationAction
import app.jubudu.domain.model.OtpDisplaySize
import app.jubudu.sms.ContactsSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first

/** The three settings the receive path reads for code delivery, as one snapshot. */
data class CodeDeliverySettings(
    val mode: CodeArrivalMode = CodeArrivalMode.DEFAULT,
    val neverFromContacts: Boolean = true,
    val markRead: Boolean = false,
    val displaySize: OtpDisplaySize = OtpDisplaySize.DEFAULT,
    val actions: Set<NotificationAction> = MessageNotifier.DEFAULT_SELECTED,
)

/** Where the router gets [CodeDeliverySettings]. Production reads a warm cache (see DataModule), never the disk per message. */
fun interface CodeSettingsSource {
    suspend fun current(): CodeDeliverySettings
}

/** Cold reader over the repository: tests and tools only. */
class RepositoryCodeSettings(
    private val settings: SettingsRepository,
) : CodeSettingsSource {
    override suspend fun current() =
        CodeDeliverySettings(
            mode = settings.codeArrivalMode.first(),
            neverFromContacts = settings.neverCodesFromContacts.first(),
            markRead = settings.markCodeMessagesRead.first(),
            displaySize = settings.otpDisplaySize.first(),
            actions = settings.notificationActions.first(),
        )
}

/** Whether a sender is a saved contact; [ContactStatus.UNKNOWN] when it cannot be known. */
fun interface ContactStatusChecker {
    suspend fun check(sender: String): ContactStatus
}

/** Contacts-provider backed checker. Without READ_CONTACTS the answer is [ContactStatus.UNKNOWN] (the sender then counts as not a contact). */
class ProviderContactStatusChecker(
    private val context: Context,
    private val contacts: ContactsSource,
) : ContactStatusChecker {
    override suspend fun check(sender: String): ContactStatus {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return ContactStatus.UNKNOWN
        }
        return if (runCatching { contacts.lookup(sender) }.getOrNull() != null) ContactStatus.YES else ContactStatus.NO
    }
}

/** What the device is doing right now, as far as code delivery cares. */
interface DeviceState {
    fun isLocked(): Boolean

    /** The app is in the foreground showing [threadId]. */
    fun isShowingConversation(threadId: Long): Boolean
}

class AndroidDeviceState(
    private val context: Context,
    private val visibleConversation: () -> Long? = { null },
) : DeviceState {
    override fun isLocked(): Boolean = context.getSystemService(KeyguardManager::class.java)?.isDeviceLocked == true

    override fun isShowingConversation(threadId: Long): Boolean = visibleConversation() == threadId
}

/** The side effects of a code delivery, behind an interface so the router's order is testable with fakes. */
interface CodeEffects {
    fun copy(code: String)

    suspend fun markRead(messageId: Long)

    /** Whether a code notification can really be posted now (see [OtpNotifier.canPost]). */
    suspend fun canPostCodeNotification(): Boolean = true

    /** Posts the notification for [style]; [NONE][CodeNotificationStyle.NONE] is never passed. */
    suspend fun notify(
        message: MessageEntity,
        code: String,
        style: CodeNotificationStyle,
        settings: CodeDeliverySettings,
    )

    /** The popup overlay is a later work order; for now this only logs the request. */
    fun requestPopup(message: MessageEntity)
}

class DefaultCodeEffects(
    private val context: Context,
    private val otpNotifier: OtpNotifier,
    private val messageNotifier: MessageNotifier,
    private val scope: CoroutineScope,
    private val markReadAction: suspend (Long) -> Unit,
) : CodeEffects {
    override fun copy(code: String) {
        // Best-effort and honest about the platform: see the setting's note and OtpClipboard.
        OtpClipboard.copy(context, code, scope)
    }

    override suspend fun markRead(messageId: Long) = markReadAction(messageId)

    override suspend fun canPostCodeNotification(): Boolean = otpNotifier.canPost()

    override suspend fun notify(
        message: MessageEntity,
        code: String,
        style: CodeNotificationStyle,
        settings: CodeDeliverySettings,
    ) {
        when (style) {
            CodeNotificationStyle.NONE -> {
                Unit
            }

            CodeNotificationStyle.NORMAL -> {
                messageNotifier.notify(message, settings.actions)
            }

            // CODE and HEADS_UP share the one code notification until the popup exists.
            CodeNotificationStyle.CODE, CodeNotificationStyle.HEADS_UP -> {
                // "Codes ignore mute": a muted sender still gets the code notification.
                otpNotifier.notify(message, code, settings.displaySize, settings.actions, ignoreMute = true)
            }
        }
    }

    override fun requestPopup(message: MessageEntity) {
        Diag.d("Router", "popup requested (overlay not available yet)", id("message", message.id))
    }
}
