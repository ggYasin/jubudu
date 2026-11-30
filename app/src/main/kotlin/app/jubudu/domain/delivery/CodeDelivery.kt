package app.jubudu.domain.delivery

import app.jubudu.domain.model.CodeArrivalMode

/** Whether the sender is a saved contact. [UNKNOWN] when the contacts permission is missing. */
enum class ContactStatus { YES, NO, UNKNOWN }

/** The kind of code that was detected. Only [VERIFICATION] codes get delivery handling. */
enum class CodeKind { VERIFICATION, OTHER }

/** What notification, if any, the message gets. */
enum class CodeNotificationStyle {
    /** No notification at all. */
    NONE,

    /** The ordinary message notification, exactly as without a code. */
    NORMAL,

    /** The code notification with a Copy action. */
    CODE,

    /** The same, as a heads-up. Also the stand-in for the popup until the overlay exists. */
    HEADS_UP,
}

/** One effect of a delivery; the order of effects is part of the decision. */
enum class CodeEffect { COPY, MARK_READ, NOTIFY, POPUP }

data class CodeDeliveryInput(
    /** The code detected for this message, or null when the message has none. */
    val codeKind: CodeKind?,
    val contact: ContactStatus,
    val mode: CodeArrivalMode,
    val neverFromContacts: Boolean,
    val markReadSetting: Boolean,
    val senderMuted: Boolean,
    /** The per-conversation switch "never retrieve code from this conversation". */
    val neverRetrieveFromConversation: Boolean,
    /** The app is in the foreground showing this message's conversation. */
    val appShowingConversation: Boolean,
    val deviceLocked: Boolean,
    /** Now minus the message's sent/received time. Negative (clock skew) counts as fresh. */
    val messageAgeMs: Long = 0L,
    /**
     * A code notification can actually be posted (notifications allowed, the code channel not
     * blocked, the Inbox section on). When false a notification does not count as "shown".
     */
    val canPostCodeNotification: Boolean = true,
    /** The popup overlay can be shown now (permission granted). When true, Popup mode posts no notification. */
    val popupAvailable: Boolean = false,
)

data class CodeActions(
    val copyToClipboard: Boolean,
    val notification: CodeNotificationStyle,
    val popup: Boolean,
    val markRead: Boolean,
    /** The effects to run, in this order. Contains exactly the effects that apply. */
    val order: List<CodeEffect>,
    /** True when the message is handled as a code message at all. */
    val codeHandled: Boolean,
)

/**
 * The pure decision for "a code arrived": what to copy, mark and show, and
 * in which order. No Android types, so every combination is table-tested.
 *
 * Rules:
 *  - A message without a verification code, a sender that is a contact while
 *    "never from contacts" is on, a conversation switched to "never retrieve"
 *    and mode OFF all mean "not a code message": no code action, the ordinary
 *    notification (none when the sender is muted). An unknown contact status
 *    counts as not a contact, so the code IS handled.
 *  - A muted sender is still a code message ("codes ignore mute"): copy and
 *    the code notification happen, only the ordinary notification is dropped.
 *  - COPY_SILENT copies and posts no notification. COPY_AND_NOTIFY copies and
 *    posts the code notification. POPUP requests the popup and does not
 *    copy by itself (the popup carries the Copy button, which also is the
 *    user gesture the platform wants for clipboard writes); its notification
 *    is the heads-up code notification until the overlay exists.
 *  - While the app shows the conversation, there is no notification and no
 *    popup, and the code is copied (a foreground app may write the clipboard).
 *  - On a locked device the popup is not requested (the heads-up stands in).
 *  - A code older than [FRESH_CODE_MS] (catch-up import, late delivery, restore) is not
 *    a code message: no copy, code notification, popup or mark read, only what an
 *    ordinary old message gets. CODE and HEADS_UP are the same notification on the
 *    high-importance code channel, so "Copy and notify" is also a heads-up.
 *  - Mark read applies only after the code was copied or shown (copy, or a code
 *    notification that can really be posted), and runs before the notification is posted,
 *    because marking read cancels the message's notifications.
 */
object CodeDelivery {
    /** A code older than this is stale: it gets what an ordinary old message gets (10 minutes, as the inbox banner). */
    const val FRESH_CODE_MS = 10L * 60 * 1000

    /**
     * Whether a code from this sender / conversation may be offered at all (copied, notified, or shown
     * in the inbox banner). The one rule shared by [decide] and the banner.
     */
    fun codeAllowed(
        contact: ContactStatus,
        neverFromContacts: Boolean,
        neverRetrieveFromConversation: Boolean,
    ): Boolean = !(neverFromContacts && contact == ContactStatus.YES) && !neverRetrieveFromConversation

    fun decide(input: CodeDeliveryInput): CodeActions {
        val handled =
            input.codeKind == CodeKind.VERIFICATION &&
                input.messageAgeMs <= FRESH_CODE_MS &&
                input.mode != CodeArrivalMode.OFF &&
                codeAllowed(input.contact, input.neverFromContacts, input.neverRetrieveFromConversation)
        if (!handled) {
            return CodeActions(
                copyToClipboard = false,
                notification = if (input.senderMuted) CodeNotificationStyle.NONE else CodeNotificationStyle.NORMAL,
                popup = false,
                markRead = false,
                order = if (input.senderMuted) emptyList() else listOf(CodeEffect.NOTIFY),
                codeHandled = false,
            )
        }
        val mode = input.mode
        val copy =
            when (mode) {
                CodeArrivalMode.COPY_SILENT, CodeArrivalMode.COPY_AND_NOTIFY -> true
                CodeArrivalMode.POPUP -> input.appShowingConversation
                CodeArrivalMode.OFF -> false
            }
        val wantsPopup = mode == CodeArrivalMode.POPUP && !input.appShowingConversation && !input.deviceLocked
        val notification =
            when {
                input.appShowingConversation -> CodeNotificationStyle.NONE

                mode == CodeArrivalMode.COPY_SILENT -> if (input.senderMuted) CodeNotificationStyle.NONE else CodeNotificationStyle.NORMAL

                mode == CodeArrivalMode.COPY_AND_NOTIFY -> CodeNotificationStyle.CODE

                // Popup mode: the card is the notification; the heads-up is only the fallback when it cannot show.
                wantsPopup && input.popupAvailable -> CodeNotificationStyle.NONE

                else -> CodeNotificationStyle.HEADS_UP
            }
        // "Shown" for mark read: copied, or a code notification that can really be posted. The popup flag does
        // not count yet (no overlay exists; the overlay work order adds it once the popup really appears).
        val codeNotification = notification == CodeNotificationStyle.CODE || notification == CodeNotificationStyle.HEADS_UP
        val shown = copy || (wantsPopup && input.popupAvailable) || (codeNotification && input.canPostCodeNotification)
        val markRead = input.markReadSetting && shown
        val order =
            buildList {
                if (copy) add(CodeEffect.COPY)
                if (markRead) add(CodeEffect.MARK_READ)
                if (notification != CodeNotificationStyle.NONE) add(CodeEffect.NOTIFY)
                if (wantsPopup) add(CodeEffect.POPUP)
            }
        return CodeActions(copy, notification, wantsPopup, markRead, order, codeHandled = true)
    }
}
