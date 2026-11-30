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
import app.jubudu.domain.delivery.CodePopupCard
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

    /** Whether the popup overlay can be shown now; when true, Popup mode posts no code notification. */
    fun canShowPopup(): Boolean = false

    /** Posts the notification for [style]; [NONE][CodeNotificationStyle.NONE] is never passed. */
    suspend fun notify(
        message: MessageEntity,
        code: String,
        style: CodeNotificationStyle,
        settings: CodeDeliverySettings,
    )

    /** Shows the popup card when the permission allows; otherwise the heads-up notification is the fallback. */
    fun requestPopup(message: MessageEntity)
}

class DefaultCodeEffects(
    private val context: Context,
    private val otpNotifier: OtpNotifier,
    private val messageNotifier: MessageNotifier,
    private val scope: CoroutineScope,
    private val popup: CodePopupPresenter = ServiceCodePopupPresenter(context, CodePopupOverlay(context, scope)),
    private val markReadAction: suspend (Long) -> Unit,
) : CodeEffects {
    override fun copy(code: String) {
        // Best-effort and honest about the platform: see the setting's note and OtpClipboard.
        OtpClipboard.copy(context, code, scope)
    }

    override suspend fun markRead(messageId: Long) = markReadAction(messageId)

    override suspend fun canPostCodeNotification(): Boolean = otpNotifier.canPost()

    override fun canShowPopup(): Boolean = popup.canShow()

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
        val code = message.extractedOtp
        if (code == null || !popup.canShow()) {
            // No permission (or no code): the heads-up code notification, posted for this mode anyway, stands in.
            Diag.d("Router", "popup not shown, heads-up stands in", id("message", message.id))
            return
        }
        popup.show(CodePopupCard(message.id, message.threadId, message.sender, code))
    }
}

/** The per-category arrival behaviour (F26), read once per incoming message. */
fun interface CategoryBehaviourSource {
    suspend fun current(): Map<app.jubudu.domain.model.Category, app.jubudu.domain.model.CategoryBehaviour>
}

/** The conversation switch "never retrieve codes" (F24) for the conversation with a sender. */
fun interface NeverRetrieveSource {
    suspend fun neverRetrieve(sender: String): Boolean
}
