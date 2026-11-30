package app.jubudu.notification

import android.content.Context
import app.jubudu.data.db.MessageEntity
import app.jubudu.data.prefs.SettingsRepository
import app.jubudu.di.ApplicationScope
import app.jubudu.diagnostics.Diag
import app.jubudu.diagnostics.DiagField.Companion.flag
import app.jubudu.diagnostics.DiagField.Companion.id
import app.jubudu.diagnostics.DiagField.Companion.label
import app.jubudu.domain.delivery.CodeDelivery
import app.jubudu.domain.delivery.CodeDeliveryInput
import app.jubudu.domain.delivery.CodeEffect
import app.jubudu.domain.delivery.CodeKind
import app.jubudu.domain.delivery.CodeNotificationStyle
import app.jubudu.domain.delivery.ContactStatus
import app.jubudu.domain.model.Category
import app.jubudu.domain.model.CategoryBehaviours
import app.jubudu.domain.model.CategoryNotify
import app.jubudu.domain.model.SubCategory
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The single notification-routing decision for an incoming message: OTP,
 * scam warning, parsed transaction/balance/bill, plain message, promotion,
 * spam, unknown-sender notification, or silence - respecting every user-facing
 * gate (blocked senders, muted senders, the
 * transaction-notification toggle, OTP auto-copy, selected actions).
 *
 * The MUTE decision is made here, once, before any notifier is chosen -
 * this is the source every incoming-message notification flows from, so a
 * muted sender cannot slip through a branch that forgot to check. The
 * per-message notifiers consult [MutedSenderGate] again before posting
 * (NotificationSectionConventionTest pins that), so a future caller that
 * reaches a notifier around this router is caught too. What a mute keeps
 * and drops (verification code and scam warning kept) is argued on [MutedSenderGate].
 *
 * Extracted from [app.jubudu.receiver.SmsReceiver] so the catch-up import
 * ([app.jubudu.work.InitialSyncWorker] via [CatchUpNotifier]) can notify
 * recent caught-up messages through EXACTLY the pipeline live deliveries
 * use - same channels, same ids, so read-cancellation and dedup keep
 * working no matter which path posted the notification.
 */
@Singleton
class IncomingMessageRouter
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val settingsRepository: SettingsRepository,
        private val otpNotifier: OtpNotifier,
        private val messageNotifier: MessageNotifier,
        private val transactionNotifier: TransactionNotifier,
        private val mutedSenderGate: MutedSenderGate,
        @ApplicationScope private val applicationScope: CoroutineScope,
        // Code delivery collaborators. Defaults (cold settings, "contacts unknown", a no-op
        // mark-read) keep unit tests that only exercise other routes constructing as before;
        // DataModule supplies the production ones (warm settings cache, real contacts, repository).
        private val codeSettings: CodeSettingsSource = RepositoryCodeSettings(settingsRepository),
        private val contactChecker: ContactStatusChecker = ContactStatusChecker { ContactStatus.UNKNOWN },
        private val deviceState: DeviceState = AndroidDeviceState(context),
        private val codeEffects: CodeEffects =
            DefaultCodeEffects(context, otpNotifier, messageNotifier, applicationScope) { },
        private val clock: WallClock = WallClock { System.currentTimeMillis() },
        private val categoryBehaviours: CategoryBehaviourSource = CategoryBehaviourSource { CategoryBehaviours.LEGACY },
        private val neverRetrieve: NeverRetrieveSource = NeverRetrieveSource { false },
    ) {
        /** Routes [entity] to its notification (or to silence). */
        suspend fun route(entity: MessageEntity) {
            val muted = mutedSenderGate.isMuted(entity.sender)
            // The routing inputs, so a "no notification arrived" report shows
            // which gate below silenced the message. Never the OTP itself.
            Diag.d(
                TAG,
                "routing",
                id("message", entity.id),
                label("category", entity.category),
                label("sub", entity.subCategory),
                flag("otp", entity.extractedOtp != null),
                flag("blocked", entity.isBlockedSender),
                flag("muted", muted),
                flag("deleted", entity.deletedAt != null),
            )
            if (entity.isBlockedSender) return
            // Born-deleted rows (keyword-blocked at ingest) are silent: no
            // OTP, transaction, scam or message notification may exist for a
            // message that was never inbox-visible.
            if (entity.deletedAt != null) return
            // A message with a detected verification code is a code delivery
            // (copy / mark read / code notification, in the order CodeDelivery
            // decides). "Codes ignore mute": this runs BEFORE the mute check
            // below, so a muted sender still gets the code actions; only its
            // ordinary message notification is dropped (the decision says so).
            val code = entity.extractedOtp
            // Exception: a scam-flagged code message, muted sender or not, is never a code
            // delivery: nothing is copied, no code notification, only the scam warning below.
            if (entity.category == Category.OTP && code != null && entity.subCategory != SubCategory.SCAM) {
                deliverCode(entity, code, muted)
                return
            }
            // What the owner chose for this category (F26): marked read on arrival, and how (or whether) it notifies.
            // A scam-flagged message keeps its warning whatever its category says.
            val behaviour = if (entity.subCategory == SubCategory.SCAM) null else categoryBehaviour(entity.category)
            if (behaviour?.markRead == true) markReadOnArrival(entity.id)
            // Muted sender: the ONE notification that survives is the scam
            // warning - muting is not accepting the risk that the sender
            // starts phishing. Everything else stays quiet (a verification
            // code is handled above). Decided before the type switch so no
            // branch below can forget it.
            if (muted) {
                if (entity.subCategory == SubCategory.SCAM) messageNotifier.notifyScam(entity)
                return
            }
            val selectedActions = settingsRepository.notificationActions.first()
            if (behaviour?.notify == CategoryNotify.OFF) return
            if (behaviour?.notify == CategoryNotify.SILENT) {
                messageNotifier.notify(entity, selectedActions, channelId = Channels.QUIET)
                return
            }
            when {
                entity.subCategory == SubCategory.SCAM -> {
                    messageNotifier.notifyScam(entity)
                }

                // Parsed transaction/balance/bill notification (opt-out via
                // settings). Balance-only updates (BANK_ALERT with a parsed
                // balance) and bill reminders (BILL with a parsed amount due)
                // ride the SAME transactionNotifications gate as transactions:
                // they are one parsed-finance surface rendered by one notifier
                // with one semantic color scheme, and a second toggle would add
                // a confusing third state for the same notification style. When
                // the setting is off - or the message has no renderable parsed
                // data (notify returns false) - control falls through to the
                // plain message notification below, i.e. today's behavior.
                (
                    entity.subCategory == SubCategory.TRANSACTION ||
                        entity.subCategory == SubCategory.BANK_ALERT ||
                        entity.subCategory == SubCategory.BILL
                ) &&
                    settingsRepository.transactionNotifications.first() &&
                    transactionNotifier.notify(entity, selectedActions) -> {
                    Unit
                }

                entity.category == Category.PERSONAL || entity.category == Category.IMPORTANT -> {
                    messageNotifier.notify(entity, selectedActions)
                }

                // Promotions always post to their own "Promotions" channel, which
                // is created BLOCKED (IMPORTANCE_NONE) - so nothing is shown until
                // the user enables the category in Android's notification settings.
                // (The in-app category setting, F26, decides BEFORE this point: off posts nothing.)
                entity.category == Category.PROMOTIONAL -> {
                    messageNotifier.notify(entity, selectedActions, channelId = Channels.PROMOTIONS)
                }

                // Spam: same shape as promotions, its own blocked channel
                // (Channels.SPAM). Ordered AFTER the scam branch above on
                // purpose - a message that is both sorted as spam and
                // FLAGGED as a scam keeps its security warning; only
                // unflagged spam lands here. MessageNotifier applies the
                // Inbox section gate like every other message notification.
                entity.category == Category.SPAM -> {
                    messageNotifier.notify(entity, selectedActions, channelId = Channels.SPAM)
                }

                // Unknown senders get the same per-thread message notification
                // on their own ENABLED channel (Channels.UNKNOWN) - a real
                // person texting from a non-contact number must not arrive
                // silently. Reusing MessageNotifier keeps the thread id band,
                // deep-link highlight and read-in-app cancellation identical
                // to plain messages.
                entity.category == Category.UNKNOWN -> {
                    messageNotifier.notify(entity, selectedActions, channelId = Channels.UNKNOWN)
                }

                // The only reachable remainder: an OTP-category message whose
                // code could not be extracted. Deliberately silent - a bare
                // "OTP" notification with nothing to copy would be noise.
                else -> {
                    Unit
                }
            }
        }

        private suspend fun categoryBehaviour(category: Category) =
            try {
                CategoryBehaviours.of(categoryBehaviours.current(), category)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CategoryBehaviours.of(CategoryBehaviours.DEFAULTS, category)
            }

        private suspend fun markReadOnArrival(messageId: Long) {
            try {
                codeEffects.markRead(messageId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Diag.e(TAG, "mark read on arrival failed", e, id("message", messageId))
            }
        }

        /**
         * Runs the code delivery for [entity]: decide ([CodeDelivery]), then
         * the effects in the decided order - copy, mark read, notify (mark
         * read cancels the message's notifications, so it must come before
         * the notification is posted).
         *
         * Clipboard: the write is attempted whatever the app's state. AOSP
         * allows OP_WRITE_CLIPBOARD without focus on every release up to the
         * current one (only reads are restricted from Android 10), so this
         * works from the background on stock Android; some phone makers block
         * it, and then the code notification's Copy action is the fallback.
         */
        private suspend fun deliverCode(
            entity: MessageEntity,
            code: String,
            muted: Boolean,
        ) {
            // Nothing in here may throw out of the receive path: the message is already stored.
            try {
                runDelivery(entity, code, muted)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Diag.e(TAG, "code delivery failed", e, id("message", entity.id))
            }
        }

        private suspend fun runDelivery(
            entity: MessageEntity,
            code: String,
            muted: Boolean,
        ) {
            val settings = codeSettings.current()
            val senderStatus =
                if (settings.neverFromContacts) {
                    try {
                        withContext(Dispatchers.IO) { contactChecker.check(entity.sender) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        ContactStatus.UNKNOWN
                    }
                } else {
                    ContactStatus.UNKNOWN
                }
            val canPost =
                try {
                    codeEffects.canPostCodeNotification()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    true
                }
            val popupAvailable =
                settings.mode == app.jubudu.domain.model.CodeArrivalMode.POPUP &&
                    try {
                        codeEffects.canShowPopup()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        false
                    }
            val actions =
                CodeDelivery.decide(
                    CodeDeliveryInput(
                        codeKind = CodeKind.VERIFICATION,
                        contact = senderStatus,
                        mode = settings.mode,
                        neverFromContacts = settings.neverFromContacts,
                        markReadSetting = settings.markRead,
                        senderMuted = muted,
                        neverRetrieveFromConversation = neverRetrieveOf(entity.sender),
                        appShowingConversation = deviceState.isShowingConversation(entity.threadId),
                        deviceLocked = deviceState.isLocked(),
                        messageAgeMs = clock.nowMs() - entity.timestamp,
                        canPostCodeNotification = canPost,
                        popupAvailable = popupAvailable,
                    ),
                )
            Diag.d(
                TAG,
                "code delivery",
                id("message", entity.id),
                label("mode", settings.mode),
                label("senderStatus", senderStatus),
                flag("handled", actions.codeHandled),
            )
            val codeNotification =
                actions.notification == CodeNotificationStyle.CODE || actions.notification == CodeNotificationStyle.HEADS_UP
            var copyFailed = false
            for (effect in actions.order) {
                // Mark read only after something was really copied or can really be seen: a failed copy
                // with no postable code notification means nobody saw the code.
                if (effect == CodeEffect.MARK_READ && copyFailed && !(codeNotification && canPost)) continue
                // One line per effect, in the order they run (the emulator scenario reads these; never the code).
                Diag.i(TAG, "code effect", id("message", entity.id), label("effect", effect))
                // Each effect is isolated: a failing copy must not stop the code notification with its Copy action.
                try {
                    when (effect) {
                        CodeEffect.COPY -> codeEffects.copy(code)
                        CodeEffect.MARK_READ -> codeEffects.markRead(entity.id)
                        CodeEffect.NOTIFY -> codeEffects.notify(entity, code, actions.notification, settings)
                        CodeEffect.POPUP -> codeEffects.requestPopup(entity)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (effect == CodeEffect.COPY) copyFailed = true
                    Diag.e(TAG, "code effect failed", e, id("message", entity.id), label("effect", effect))
                }
            }
        }

        private suspend fun neverRetrieveOf(sender: String): Boolean =
            try {
                neverRetrieve.neverRetrieve(sender)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                false
            }

        private companion object {
            const val TAG = "Router"
        }
    }
