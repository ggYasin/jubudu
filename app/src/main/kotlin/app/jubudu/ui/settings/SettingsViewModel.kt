package app.jubudu.ui.settings

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import app.jubudu.data.backup.SettingsBackupManager
import app.jubudu.data.backup.SettingsRestoreResult
import app.jubudu.data.prefs.SettingsRepository
import app.jubudu.data.repository.MessageRepository
import app.jubudu.data.repository.SenderBlocker
import app.jubudu.data.repository.SenderMuter
import app.jubudu.di.IoDispatcher
import app.jubudu.diagnostics.Diag
import app.jubudu.diagnostics.DiagField.Companion.flag
import app.jubudu.domain.calendar.CalendarStyle
import app.jubudu.domain.calendar.CalendarSystem
import app.jubudu.domain.calendar.ShamsiDigits
import app.jubudu.domain.calendar.ShamsiMonthNames
import app.jubudu.domain.model.BackupKeep
import app.jubudu.domain.model.BinRetention
import app.jubudu.domain.model.Category
import app.jubudu.domain.model.CategoryBehaviour
import app.jubudu.domain.model.CategoryBehaviours
import app.jubudu.domain.model.CodeArrivalMode
import app.jubudu.domain.model.DelayedSendDelay
import app.jubudu.domain.model.EnabledSections
import app.jubudu.domain.model.FinanceTab
import app.jubudu.domain.model.InboxPill
import app.jubudu.domain.model.IranUnit
import app.jubudu.domain.model.LogoBackground
import app.jubudu.domain.model.MessageSortOrder
import app.jubudu.domain.model.MessageTextSize
import app.jubudu.domain.model.NotificationAction
import app.jubudu.domain.model.OtpAutoDeletePolicy
import app.jubudu.domain.model.OtpDisplaySize
import app.jubudu.domain.model.StartDestination
import app.jubudu.domain.model.SwipeAction
import app.jubudu.domain.model.SwipeDeadZone
import app.jubudu.domain.model.ThemeMode
import app.jubudu.domain.model.TimeFormat
import app.jubudu.domain.model.ViewOptions
import app.jubudu.ui.alerts.AlertFilter
import app.jubudu.ui.common.BackupFrequency
import app.jubudu.ui.common.LastBackupStatus
import app.jubudu.ui.common.UiPrefs
import app.jubudu.ui.composemsg.ContactSuggestion
import app.jubudu.ui.composemsg.ContactSuggestions
import app.jubudu.ui.composemsg.contactSuggestionFeed
import app.jubudu.ui.conversation.ConversationSelectionBarLayout
import app.jubudu.ui.conversation.MessageSelectionAction
import app.jubudu.ui.finance.BalanceVisibility
import app.jubudu.ui.inbox.InboxPillConfig
import app.jubudu.ui.navigation.PillConfig
import app.jubudu.work.BackupWorker
import app.jubudu.work.RecategorizeWorker
import app.jubudu.work.ReminderAlarmScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class SettingsUiState(
    // region Appearance
    val theme: ThemeMode = ThemeMode.SYSTEM,
    // endregion
    val dynamicColor: Boolean = true,
    /** Parsed card under a tapped bank/OTP bubble; default OFF (mirrors the repository). */
    val showTransactionDetails: Boolean = false,
    /** Conversations/messages ordered by received (default) or sent time. */
    val messageSortOrder: MessageSortOrder = MessageSortOrder.RECEIVED,
    /** Recycle bin for deleted messages (retention set separately); default ON. */
    val recycleBinEnabled: Boolean = true,
    val keepProviderMessages: Boolean = true,
    /** How long the recycle bin keeps entries (F4). */
    val binRetention: BinRetention = BinRetention.DEFAULT,
    val showRichAvatars: Boolean = true,
    /** Privacy gate: false masks Finance balances behind the device lock. */
    val showBalance: Boolean = true,
    val deliveryReports: Boolean = false,
    /** Auto-fold accented letters on send when it makes the SMS cheaper; default OFF. */
    val stripAccents: Boolean = false,
    /** Hold each Send for a cancellable delay (GitHub #40); default OFF per the maintainer. */
    val delayedSendEnabled: Boolean = false,
    // region Messages
    val delayedSendDelay: DelayedSendDelay = DelayedSendDelay.DEFAULT,
    val mmsSendingEnabled: Boolean = true,
    // endregion
    // region Notifications
    val notificationActions: Set<NotificationAction> = setOf(NotificationAction.MARK_READ, NotificationAction.REPLY),
    val transactionNotifications: Boolean = true,
    // endregion
    // region Messages
    val conversationShortcuts: Boolean = true,
    /**
     * Direct call (opt-in, default OFF): the Call button places the call
     * instead of opening the dialer. Only ever true while CALL_PHONE is
     * granted - see [SettingsViewModel.setDirectCall].
     */
    val directCall: Boolean = false,
    // endregion
    // region Appearance
    val logoBackground: LogoBackground = LogoBackground.NONE,
    val messageTextSize: MessageTextSize = MessageTextSize.DEFAULT,
    val viewOptions: ViewOptions = ViewOptions(),
    val timeFormat: TimeFormat = TimeFormat.SYSTEM,
    val calendarStyle: CalendarStyle = CalendarStyle(),
    val dateTapSwitchesCalendar: Boolean = true,
    // endregion
    // region Inbox
    val swipeActionsEnabled: Boolean = true,
    val swipeActionStart: SwipeAction = SwipeAction.ARCHIVE,
    val swipeActionEnd: SwipeAction = SwipeAction.DELETE,
    /** Per-row band where a swipe never starts; off by default. */
    val swipeDeadZone: SwipeDeadZone = SwipeDeadZone.DEFAULT,
    // endregion
    val defaultDestination: StartDestination = StartDestination.INBOX,
    /** Which top-level sections (tabs) are enabled; a view choice only. */
    val sections: EnabledSections = EnabledSections(),
    // region Inbox
    val defaultInboxFilter: Category? = null,
    // endregion
    // region Finance
    val defaultFinanceFilter: FinanceTab = FinanceTab.ACCOUNTS,
    /** Forced parsing currency (ISO code), or null for automatic detection. */
    val financeCurrency: String? = null,
    /** Unit Iranian Rial amounts are shown in. */
    val financeDisplayUnit: IranUnit = IranUnit.TOMAN,
    // endregion
    // region Otp
    val codeArrivalMode: CodeArrivalMode = CodeArrivalMode.DEFAULT,
    val neverCodesFromContacts: Boolean = true,
    val markCodeMessagesRead: Boolean = true,
    val otpAutoDeletePolicy: OtpAutoDeletePolicy = OtpAutoDeletePolicy.NEVER,
    val otpDisplaySize: OtpDisplaySize = OtpDisplaySize.DEFAULT,
    // endregion
    // region Signature
    val signature: String = "",
    // endregion
    // region Backup
    val backupFrequency: BackupFrequency = BackupFrequency.OFF,
    /** SAF tree uri of the automatic-backup directory; null until the user picks one. */
    val backupDirectoryUri: String? = null,
    /** Raised by the worker when the chosen directory vanished or its grant was revoked. */
    val backupDirectoryError: Boolean = false,
    val backupKeep: BackupKeep = BackupKeep.DEFAULT,
    val backupIncludeAttachments: Boolean = true,
    val backupIncludeBin: Boolean = true,
    /** Outcome of the last message backup; null before the first one. */
    val lastBackupStatus: LastBackupStatus? = null,
    // endregion
    // region Messages
    val blockedSenders: List<String> = emptyList(),
    /** Muted senders, normalized and sorted - what the muted-senders dialog lists. */
    val mutedSenders: List<String> = emptyList(),
    /** Keywords that route matching incoming messages straight to the bin. */
    val blockedKeywords: List<String> = emptyList(),
    /** Non-null while a manual re-sort is enqueued/running (drives the inline progress row). */
    val sortProgress: SortProgress? = null,
    // endregion
    // region Persian
    // endregion
    // region Codes
    // endregion
    val busy: Boolean = false,
)

/** Progress of the manual "Sort messages again" run, mirrored from WorkManager. */
data class SortProgress(
    val processed: Int,
    val total: Int,
)

/** One-off outcomes surfaced as snackbars. */
sealed interface SettingsEvent {
    data object BackupStarted : SettingsEvent

    /** Directory picker cancelled while enabling a frequency: automatic backups stay off. */
    data object BackupDirectoryDeclined : SettingsEvent

    data object SettingsBackupDone : SettingsEvent

    data object SettingsBackupFailed : SettingsEvent

    /** Settings restore succeeded; carries applied/skipped entry counts. */
    data class SettingsRestoreDone(
        val result: SettingsRestoreResult,
    ) : SettingsEvent

    /** Settings restore failed: not a settings backup, or unreadable. */
    data object SettingsRestoreFailed : SettingsEvent

    /**
     * A mute was refused because the sender is BLOCKED: blocked senders
     * are already binned and silent, so a mute would be a dead entry.
     */
    data object MuteRefusedBlocked : SettingsEvent

    /** Manual re-sort finished; [count] messages were re-categorized. */
    data class SortDone(
        val count: Int,
    ) : SettingsEvent

    /** Manual OTP cleanup finished; [count] messages were deleted. */
    data class OtpCleared(
        val count: Int,
    ) : SettingsEvent

    /** Manual OTP cleanup found nothing matching the chosen range. */
    data object OtpClearEmpty : SettingsEvent

    /**
     * A section toggle was refused because it targeted the LAST enabled
     * section - the user is told why instead of watching a dead switch.
     */
    data object LastSectionKept : SettingsEvent

    /**
     * Direct call could not be switched on because the CALL_PHONE request
     * was denied: the toggle stays OFF and the user is told why, instead of
     * a switch that reads ON while the permission it needs is missing.
     */
    data object DirectCallDenied : SettingsEvent

    /**
     * Direct call was switched OFF because the CALL_PHONE grant had been
     * revoked (system settings) since it was enabled - the stored value
     * follows the grant, so the toggle never lies.
     */
    data object DirectCallRevoked : SettingsEvent
}

/**
 * A requested-but-unconfirmed manual OTP cleanup: the count backs the
 * confirmation dialog, and the cutoff is frozen at request time so the
 * confirmed deletion targets exactly what was counted.
 */
data class PendingOtpClear(
    val range: ClearOtpRange,
    val cutoffMs: Long,
    val count: Int,
)

/** A requested-but-unconfirmed SHORTER bin retention: [count] entries would be removed for good at once. */
data class PendingBinRetention(
    val retention: BinRetention,
    val count: Int,
)

@HiltViewModel
class SettingsViewModel
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val settings: SettingsRepository,
        private val uiPrefs: UiPrefs,
        private val messageRepository: MessageRepository,
        private val senderBlocker: SenderBlocker,
        private val senderMuter: SenderMuter,
        private val contactSuggestions: ContactSuggestions,
        private val settingsBackupManager: SettingsBackupManager,
        private val workManager: WorkManager,
        private val balanceVisibility: BalanceVisibility,
        private val reminderAlarmScheduler: ReminderAlarmScheduler,
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    ) : ViewModel() {
        private val busy = MutableStateFlow(false)

        // region Messages

        /** Current text in the block dialog's sender field (drives autocomplete). */
        private val senderQuery = MutableStateFlow("")

        // endregion

        // region Otp

        /** Non-null while the OTP-cleanup confirmation dialog should be showing. */
        private val pendingOtpClearFlow = MutableStateFlow<PendingOtpClear?>(null)

        private val pendingBinRetentionFlow = MutableStateFlow<PendingBinRetention?>(null)
        val pendingBinRetention: StateFlow<PendingBinRetention?> = pendingBinRetentionFlow
        val pendingOtpClear: StateFlow<PendingOtpClear?> = pendingOtpClearFlow

        // endregion

        private val events = MutableSharedFlow<SettingsEvent>()
        val eventFlow: SharedFlow<SettingsEvent> = events

        // region Messages

        /**
         * The manual re-sort run, observed straight from WorkManager - the
         * ViewModel never owns the work, so progress survives navigation and
         * process death exactly like the initial import.
         */
        private val sortWorkInfo: Flow<WorkInfo?> =
            workManager
                .getWorkInfosForUniqueWorkFlow(RecategorizeWorker.WORK_NAME)
                .map { infos -> infos.firstOrNull() }

        private val sortProgress: Flow<SortProgress?> =
            sortWorkInfo.map { info ->
                when (info?.state) {
                    WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING, WorkInfo.State.BLOCKED -> {
                        SortProgress(
                            processed = info.progress.getInt(RecategorizeWorker.PROGRESS_PROCESSED, 0),
                            total = info.progress.getInt(RecategorizeWorker.PROGRESS_TOTAL, 0),
                        )
                    }

                    else -> {
                        null
                    }
                }
            }

        // endregion

        init {
            // Direct call follows the CALL_PHONE grant: a stored ON whose
            // permission was revoked in system settings since is switched
            // back OFF (and explained) the moment Settings observes it, so
            // the toggle never reads ON for a call the device would refuse.
            // The call surfaces re-check the grant at call time regardless.
            viewModelScope.launch(ioDispatcher) {
                settings.directCall.collect { on ->
                    if (on && !DirectCall.isPermitted(context)) {
                        settings.setDirectCall(false)
                        // This runs during the screen's first composition,
                        // before its LaunchedEffect collects eventFlow; a
                        // SharedFlow without replay drops an emit nobody is
                        // collecting, which silenced this very explanation
                        // on device. Wait for the audience, then speak.
                        events.subscriptionCount.first { it > 0 }
                        events.emit(SettingsEvent.DirectCallRevoked)
                    }
                }
            }
            // Completion snackbar: emitted once when a run observed active in
            // THIS session finishes successfully (a stale SUCCEEDED record
            // from a previous session stays silent).
            viewModelScope.launch {
                var sawActiveRun = false
                sortWorkInfo.collect { info ->
                    when {
                        info == null -> {
                            Unit
                        }

                        !info.state.isFinished -> {
                            sawActiveRun = true
                        }

                        info.state == WorkInfo.State.SUCCEEDED && sawActiveRun -> {
                            sawActiveRun = false
                            events.emit(
                                SettingsEvent.SortDone(info.outputData.getInt(RecategorizeWorker.OUTPUT_COUNT, 0)),
                            )
                        }

                        else -> {
                            sawActiveRun = false
                        }
                    }
                }
            }
        }

        private data class AppearanceState(
            val theme: ThemeMode,
            val dynamicColor: Boolean,
            val showTransactionDetails: Boolean,
            val showRichAvatars: Boolean,
            val showBalance: Boolean,
            /** Filled by the second combine stage (combine() maxes out at 5 flows). */
            val logoBackground: LogoBackground = LogoBackground.NONE,
            /** Filled by the third combine stage. */
            val recycleBinEnabled: Boolean = true,
            /** Filled by the fourth combine stage. */
            val messageSortOrder: MessageSortOrder = MessageSortOrder.RECEIVED,
            /** Filled by the fifth combine stage (GitHub #157). */
            val messageTextSize: MessageTextSize = MessageTextSize.DEFAULT,
            val viewOptions: ViewOptions = ViewOptions(),
            /** Filled by the sixth combine stage (GitHub #158). */
            val timeFormat: TimeFormat = TimeFormat.SYSTEM,
            /** Filled by the seventh and eighth combine stages (F13). */
            val calendarStyle: CalendarStyle = CalendarStyle(),
            val dateTapSwitchesCalendar: Boolean = true,
            /** Filled by the ninth combine stage (delete guard). */
            val keepProviderMessages: Boolean = true,
            /** Filled by the tenth combine stage (F4). */
            val binRetention: BinRetention = BinRetention.DEFAULT,
        )

        // region Notifications
        private data class NotificationState(
            val deliveryReports: Boolean,
            val notificationActions: Set<NotificationAction>,
            val transactionNotifications: Boolean,
            /** Filled by the second combine stage (combine() maxes out at 5 flows). */
            val stripAccents: Boolean = false,
            val conversationShortcuts: Boolean = true,
            /** Filled by the third combine stage. */
            val delayedSendEnabled: Boolean = false,
            val delayedSendDelay: DelayedSendDelay = DelayedSendDelay.DEFAULT,
            /** Filled by the fourth combine stage. */
            val mmsSendingEnabled: Boolean = true,
            /** Filled by the fifth combine stage. */
            val directCall: Boolean = false,
        )

        // endregion

        private data class GestureStartupState(
            val swipeStart: SwipeAction,
            val swipeEnd: SwipeAction,
            val destination: StartDestination,
            val inboxFilter: Category?,
            val financeFilter: FinanceTab,
            /** Filled by the second combine stage (combine() maxes out at 5 flows). */
            val swipeDeadZone: SwipeDeadZone = SwipeDeadZone.DEFAULT,
            val swipeActionsEnabled: Boolean = true,
            /** Filled by the third combine stage. */
            val sections: EnabledSections = EnabledSections(),
            /** Filled by the fourth combine stage. */
            val financeCurrency: String? = null,
            /** Filled by the fifth combine stage. */
            val financeDisplayUnit: IranUnit = IranUnit.TOMAN,
        )

        private val appearance =
            combine(
                settings.theme,
                uiPrefs.dynamicColor,
                settings.showTransactionDetails,
                settings.showRichAvatars,
                settings.showBalance,
                ::AppearanceState,
            ).combine(settings.logoBackground) { appearance, logoBackground ->
                appearance.copy(logoBackground = logoBackground)
            }.combine(settings.recycleBinEnabled) { appearance, binEnabled ->
                appearance.copy(recycleBinEnabled = binEnabled)
            }.combine(settings.messageSortOrder) { appearance, sortOrder ->
                appearance.copy(messageSortOrder = sortOrder)
            }.combine(settings.messageTextSize) { appearance, textSize ->
                appearance.copy(messageTextSize = textSize)
            }.combine(settings.viewOptions) { appearance, options ->
                appearance.copy(viewOptions = options)
            }.combine(settings.timeFormat) { appearance, timeFormat ->
                appearance.copy(timeFormat = timeFormat)
            }.combine(settings.calendarStyle) { appearance, style ->
                appearance.copy(calendarStyle = style)
            }.combine(settings.dateTapSwitchesCalendar) { appearance, tapSwitches ->
                appearance.copy(dateTapSwitchesCalendar = tapSwitches)
            }.combine(settings.keepProviderMessages) { appearance, keep ->
                appearance.copy(keepProviderMessages = keep)
            }.combine(settings.binRetention) { appearance, retention ->
                appearance.copy(binRetention = retention)
            }

        // region Notifications
        private val notifications =
            combine(
                uiPrefs.deliveryReports,
                settings.notificationActions,
                settings.transactionNotifications,
                ::NotificationState,
            ).combine(
                combine(uiPrefs.stripAccents, settings.conversationShortcuts, ::Pair),
            ) { notifications, (strip, shortcuts) ->
                notifications.copy(stripAccents = strip, conversationShortcuts = shortcuts)
            }.combine(
                combine(settings.delayedSendEnabled, settings.delayedSendDelay, ::Pair),
            ) { notifications, (enabled, delay) ->
                notifications.copy(delayedSendEnabled = enabled, delayedSendDelay = delay)
            }.combine(settings.mmsSendingEnabled) { notifications, mmsSending ->
                notifications.copy(mmsSendingEnabled = mmsSending)
            }.combine(settings.directCall) { notifications, direct ->
                notifications.copy(directCall = direct)
            }
        // endregion

        private val gestureStartup =
            combine(
                settings.swipeActionStart,
                settings.swipeActionEnd,
                settings.defaultDestination,
                settings.defaultInboxFilter,
                settings.defaultFinanceFilter,
                ::GestureStartupState,
            ).combine(settings.swipeDeadZone) { gestures, zone ->
                gestures.copy(swipeDeadZone = zone)
            }.combine(settings.swipeActionsEnabled) { gestures, enabled ->
                gestures.copy(swipeActionsEnabled = enabled)
            }.combine(settings.enabledSections) { gestures, sections ->
                gestures.copy(sections = sections)
            }.combine(settings.financeCurrency) { gestures, currency ->
                gestures.copy(financeCurrency = currency)
            }.combine(settings.financeDisplayUnit) { gestures, unit ->
                gestures.copy(financeDisplayUnit = unit)
            }

        // region Otp
        private val codeDelivery =
            combine(
                settings.codeArrivalMode,
                settings.neverCodesFromContacts,
                settings.markCodeMessagesRead,
                ::Triple,
            )

        private val otp =
            combine(settings.otpAutoDeletePolicy, settings.otpDisplaySize, codeDelivery, ::Triple)

        // endregion

        private data class BackupExportState(
            val keep: BackupKeep = BackupKeep.DEFAULT,
            val includeAttachments: Boolean = true,
            val includeBin: Boolean = true,
            val status: LastBackupStatus? = null,
        )

        private val backupExport =
            combine(
                settings.backupKeep,
                settings.backupIncludeAttachments,
                settings.backupIncludeBin,
                uiPrefs.lastBackupStatus,
                ::BackupExportState,
            )

        private data class OtherState(
            val signature: String,
            val backupFrequency: BackupFrequency,
            val blockedSenders: Set<String>,
            val backupDirectoryUri: String?,
            val backupDirectoryError: Boolean,
            val backup: BackupExportState = BackupExportState(),
            /** Filled by the later combine stages (combine() maxes out at 5 flows). */
            val blockedKeywords: Set<String> = emptySet(),
            val mutedSenders: Set<String> = emptySet(),
        )

        private val other =
            combine(
                settings.signature,
                uiPrefs.backupFrequency,
                settings.blockedSenders,
                uiPrefs.backupDirectoryUri,
                uiPrefs.backupDirectoryError,
                ::OtherState,
            ).combine(backupExport) { other, backup ->
                other.copy(backup = backup)
            }.combine(settings.blockedKeywords) { other, keywords ->
                other.copy(blockedKeywords = keywords)
            }.combine(settings.mutedSenders) { other, muted ->
                other.copy(mutedSenders = muted)
            }

        // Flows that feed the settings screen state must be declared ABOVE this property
        // (property initialisation order); setters can go in the regions at the end of the class.
        val uiState: StateFlow<SettingsUiState> =
            combine(
                combine(appearance, gestureStartup, ::Pair),
                notifications,
                otp,
                other,
                combine(sortProgress, busy, ::Pair),
            ) {
                (appearanceState, gestures),
                notificationState,
                (autoDelete, size, delivery),
                otherState,
                (sortState, isBusy),
                ->
                SettingsUiState(
                    theme = appearanceState.theme,
                    dynamicColor = appearanceState.dynamicColor,
                    showTransactionDetails = appearanceState.showTransactionDetails,
                    messageSortOrder = appearanceState.messageSortOrder,
                    recycleBinEnabled = appearanceState.recycleBinEnabled,
                    keepProviderMessages = appearanceState.keepProviderMessages,
                    binRetention = appearanceState.binRetention,
                    showRichAvatars = appearanceState.showRichAvatars,
                    logoBackground = appearanceState.logoBackground,
                    messageTextSize = appearanceState.messageTextSize,
                    viewOptions = appearanceState.viewOptions,
                    timeFormat = appearanceState.timeFormat,
                    calendarStyle = appearanceState.calendarStyle,
                    dateTapSwitchesCalendar = appearanceState.dateTapSwitchesCalendar,
                    showBalance = appearanceState.showBalance,
                    deliveryReports = notificationState.deliveryReports,
                    stripAccents = notificationState.stripAccents,
                    delayedSendEnabled = notificationState.delayedSendEnabled,
                    delayedSendDelay = notificationState.delayedSendDelay,
                    mmsSendingEnabled = notificationState.mmsSendingEnabled,
                    notificationActions = notificationState.notificationActions,
                    transactionNotifications = notificationState.transactionNotifications,
                    conversationShortcuts = notificationState.conversationShortcuts,
                    directCall = notificationState.directCall,
                    swipeActionsEnabled = gestures.swipeActionsEnabled,
                    swipeActionStart = gestures.swipeStart,
                    swipeActionEnd = gestures.swipeEnd,
                    swipeDeadZone = gestures.swipeDeadZone,
                    defaultDestination = gestures.destination,
                    sections = gestures.sections,
                    defaultInboxFilter = gestures.inboxFilter,
                    defaultFinanceFilter = gestures.financeFilter,
                    financeCurrency = gestures.financeCurrency,
                    financeDisplayUnit = gestures.financeDisplayUnit,
                    codeArrivalMode = delivery.first,
                    neverCodesFromContacts = delivery.second,
                    markCodeMessagesRead = delivery.third,
                    otpAutoDeletePolicy = autoDelete,
                    otpDisplaySize = size,
                    signature = otherState.signature,
                    backupFrequency = otherState.backupFrequency,
                    backupDirectoryUri = otherState.backupDirectoryUri,
                    backupDirectoryError = otherState.backupDirectoryError,
                    backupKeep = otherState.backup.keep,
                    backupIncludeAttachments = otherState.backup.includeAttachments,
                    backupIncludeBin = otherState.backup.includeBin,
                    lastBackupStatus = otherState.backup.status,
                    blockedSenders = otherState.blockedSenders.sorted(),
                    blockedKeywords = otherState.blockedKeywords.sorted(),
                    mutedSenders = otherState.mutedSenders.sorted(),
                    sortProgress = sortState,
                    busy = isBusy,
                )
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SettingsUiState())

        // region Appearance
        fun setTheme(value: ThemeMode) = launchIo { settings.setTheme(value) }

        fun setDynamicColor(value: Boolean) = launchIo { uiPrefs.setDynamicColor(value) }

        // endregion

        // region Messages
        fun setShowTransactionDetails(value: Boolean) = launchIo { settings.setShowTransactionDetails(value) }

        fun setMessageSortOrder(value: MessageSortOrder) = launchIo { settings.setMessageSortOrder(value) }

        fun setRecycleBinEnabled(value: Boolean) = launchIo { settings.setRecycleBinEnabled(value) }

        /**
         * Saves a longer (or equal) retention at once. A SHORTER one that would
         * purge entries already in the bin first asks, with the count, via
         * [pendingBinRetention]; nothing is saved (so nothing is purged) until
         * [confirmBinRetention].
         */
        fun setBinRetention(value: BinRetention) =
            launchIo {
                val current = settings.binRetention.first()
                val shorter = value.days != null && (current.days == null || value.days < current.days)
                val cutoff = if (shorter) value.cutoffMs(System.currentTimeMillis()) else null
                val count = if (cutoff != null) messageRepository.countExpiredBin(cutoff) else 0
                if (count > 0) {
                    pendingBinRetentionFlow.value = PendingBinRetention(value, count)
                } else {
                    settings.setBinRetention(value)
                }
            }

        fun confirmBinRetention() =
            launchIo {
                val pending = pendingBinRetentionFlow.value ?: return@launchIo
                pendingBinRetentionFlow.value = null
                settings.setBinRetention(pending.retention)
            }

        fun dismissBinRetention() {
            pendingBinRetentionFlow.value = null
        }

        fun setKeepProviderMessages(value: Boolean) = launchIo { settings.setKeepProviderMessages(value) }

        // endregion

        // region Appearance
        fun setShowRichAvatars(value: Boolean) = launchIo { settings.setShowRichAvatars(value) }

        // endregion

        // region Finance

        /**
         * Any write to the balance gate drops the session reveal first, so a
         * previously unlocked session can never survive an OFF→ON→OFF cycle:
         * turning the setting off re-masks immediately.
         */
        fun setShowBalance(value: Boolean) =
            launchIo {
                balanceVisibility.conceal()
                settings.setShowBalance(value)
            }

        // endregion

        // region Notifications
        fun setNotificationActions(value: Set<NotificationAction>) = launchIo { settings.setNotificationActions(value) }

        fun setTransactionNotifications(value: Boolean) = launchIo { settings.setTransactionNotifications(value) }

        /** The per-category arrival behaviour for the Notifications > Categories dialog (F26). */
        val categoryBehaviours: StateFlow<Map<Category, CategoryBehaviour>> =
            settings.categoryBehaviours
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CategoryBehaviours.DEFAULTS)

        fun setCategoryBehaviour(
            category: Category,
            behaviour: CategoryBehaviour,
        ) = launchIo { settings.setCategoryBehaviour(category, behaviour) }

        // endregion

        // region Messages
        fun setConversationShortcuts(value: Boolean) = launchIo { settings.setConversationShortcuts(value) }

        /**
         * Direct call may only ever be stored ON while CALL_PHONE is granted.
         * The screen requests the permission first (Activity result API) and
         * then calls this with the user's INTENT (true), never the dialog's
         * answer: the grant is re-read HERE, from the package manager, so
         * there is one source of truth and no caller can store a true the
         * device cannot honour. A denied or missing grant leaves the
         * preference OFF and explains why via [SettingsEvent.DirectCallDenied]
         * - a denial must never look like a switch that does nothing. OFF is
         * always accepted.
         */
        fun setDirectCall(value: Boolean) =
            launchIo {
                if (value && !DirectCall.isPermitted(context)) {
                    settings.setDirectCall(false)
                    events.emit(SettingsEvent.DirectCallDenied)
                } else {
                    settings.setDirectCall(value)
                }
            }

        // endregion

        // region Appearance
        fun setLogoBackground(value: LogoBackground) = launchIo { settings.setLogoBackground(value) }

        fun setViewOptions(value: ViewOptions) =
            launchIo {
                settings.setListDensity(value.density)
                settings.setPreviewLines(value.previewLines)
                settings.setShowAvatars(value.showAvatars)
                settings.setShowCategoryTag(value.showCategoryTag)
                settings.setHighlightAmounts(value.highlight)
                settings.setRowTimeStyle(value.timeStyle)
            }

        fun setMessageTextSize(value: MessageTextSize) = launchIo { settings.setMessageTextSize(value) }

        fun setTimeFormat(value: TimeFormat) = launchIo { settings.setTimeFormat(value) }

        fun setCalendarSystem(value: CalendarSystem) = launchIo { settings.setCalendarSystem(value) }

        fun setDateTapSwitchesCalendar(value: Boolean) = launchIo { settings.setDateTapSwitchesCalendar(value) }

        fun setShamsiMonthNames(value: ShamsiMonthNames) = launchIo { settings.setShamsiMonthNames(value) }

        fun setShamsiDigits(value: ShamsiDigits) = launchIo { settings.setShamsiDigits(value) }

        // endregion

        // region Inbox
        fun setInboxPillOrder(value: List<InboxPill>) = launchIo { settings.setInboxPillOrder(value) }

        fun setInboxHiddenPills(value: Set<InboxPill>) = launchIo { settings.setInboxHiddenPills(value) }

        fun setInboxUnreadToggle(value: Boolean) = launchIo { settings.setInboxUnreadToggle(value) }

        // endregion

        // region Finance
        fun setFinancePillOrder(value: List<FinanceTab>) = launchIo { settings.setFinancePillOrder(value) }

        fun setFinanceHiddenPills(value: Set<FinanceTab>) = launchIo { settings.setFinanceHiddenPills(value) }

        // endregion

        // region Alerts
        fun setAlertsPillOrder(value: List<AlertFilter>) = launchIo { settings.setAlertsPillOrder(value) }

        fun setAlertsHiddenPills(value: Set<AlertFilter>) = launchIo { settings.setAlertsHiddenPills(value) }

        // endregion

        // region Inbox
        fun resetInboxPillOrder() = setInboxPillOrder(InboxPill.entries.toList())

        // endregion

        // region Finance
        fun resetFinancePillOrder() = setFinancePillOrder(FinanceTab.entries.toList())

        // endregion

        // region Alerts
        fun resetAlertsPillOrder() = setAlertsPillOrder(AlertFilter.entries.toList())

        // endregion

        // region Messages
        fun setSelectionActionOrder(value: List<MessageSelectionAction>) = launchIo { settings.setMessageSelectionActionOrder(value) }

        fun resetSelectionActionOrder() = setSelectionActionOrder(ConversationSelectionBarLayout.defaultOrder)

        // endregion

        // region Inbox
        fun setSwipeActionsEnabled(value: Boolean) = launchIo { settings.setSwipeActionsEnabled(value) }

        fun setSwipeActionStart(value: SwipeAction) = launchIo { settings.setSwipeActionStart(value) }

        fun setSwipeActionEnd(value: SwipeAction) = launchIo { settings.setSwipeActionEnd(value) }

        fun setSwipeDeadZone(value: SwipeDeadZone) = launchIo { settings.setSwipeDeadZone(value) }

        // endregion

        // region Startup
        fun setDefaultDestination(value: StartDestination) = launchIo { settings.setDefaultDestination(value) }

        // endregion

        /**
         * Enables/disables a whole section (tab). The last-enabled guard is
         * enforced HERE, against the freshly read state: disabling the only
         * remaining section is refused and explained via
         * [SettingsEvent.LastSectionKept] rather than left as a switch that
         * silently snaps back. Disabling is a view choice - ingestion and
         * extraction keep running for the hidden section.
         */
        fun setSectionEnabled(
            tab: StartDestination,
            value: Boolean,
        ) = launchIo {
            if (!value && !settings.enabledSections.first().canDisable(tab)) {
                events.emit(SettingsEvent.LastSectionKept)
                return@launchIo
            }
            when (tab) {
                StartDestination.INBOX -> {
                    settings.setInboxSectionEnabled(value)
                }

                StartDestination.FINANCE -> {
                    settings.setFinanceSectionEnabled(value)
                }

                StartDestination.ALERTS -> {
                    settings.setAlertsSectionEnabled(value)
                    // Alerts off must stop the WAKE-UPS, not just the
                    // notification: cancel every registered bill-due alarm.
                    // Re-enabling re-registers them from the reminders that
                    // kept being parsed while the section was hidden.
                    if (value) reminderAlarmScheduler.rescheduleAll() else reminderAlarmScheduler.cancelUpcoming()
                }
            }
        }

        // region Inbox
        fun setDefaultInboxFilter(value: Category?) = launchIo { settings.setDefaultInboxFilter(value) }

        // endregion

        // region Finance
        fun setDefaultFinanceFilter(value: FinanceTab) = launchIo { settings.setDefaultFinanceFilter(value) }

        fun setFinanceCurrency(value: String?) = launchIo { settings.setFinanceCurrency(value) }

        fun setFinanceDisplayUnit(value: IranUnit) = launchIo { settings.setFinanceDisplayUnit(value) }

        // endregion

        // region Notifications
        fun setDeliveryReports(value: Boolean) = launchIo { uiPrefs.setDeliveryReports(value) }

        // endregion

        // region Messages
        fun setStripAccents(value: Boolean) = launchIo { uiPrefs.setStripAccents(value) }

        fun setDelayedSendEnabled(value: Boolean) = launchIo { settings.setDelayedSendEnabled(value) }

        fun setMmsSendingEnabled(value: Boolean) = launchIo { settings.setMmsSendingEnabled(value) }

        fun setDelayedSendDelay(value: DelayedSendDelay) = launchIo { settings.setDelayedSendDelay(value) }

        // endregion

        // region Inbox

        /** Current pill order per screen, for the reorder dialogs. */
        val inboxPillOrder: StateFlow<List<InboxPill>> =
            settings.inboxPillOrder
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), InboxPill.entries.toList())

        /** Order + hidden set together, for the Inbox pill rows and dialogs. */
        val inboxPills: StateFlow<InboxPillConfig> =
            combine(settings.inboxPillOrder, settings.inboxHiddenPills, ::InboxPillConfig)
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), InboxPillConfig())

        val swipeBetweenCategories: StateFlow<Boolean> =
            settings.swipeBetweenCategories
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

        fun setSwipeBetweenCategories(value: Boolean) = launchIo { settings.setSwipeBetweenCategories(value) }

        val inboxTabsAtBottom: StateFlow<Boolean> =
            settings.inboxTabsAtBottom
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

        fun setInboxTabsAtBottom(value: Boolean) = launchIo { settings.setInboxTabsAtBottom(value) }

        val inboxUnreadToggle: StateFlow<Boolean> =
            settings.inboxUnreadToggle
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

        // endregion

        // region Finance

        /**
         * Order + hidden set for the Finance and Alerts pills, resolved by
         * the same [PillConfig] the Inbox uses - the reorder and visibility
         * dialogs of all three screens read one shape.
         */
        val financePills: StateFlow<PillConfig<FinanceTab>> =
            combine(settings.financePillOrder, settings.financeHiddenPills) { order, hidden ->
                PillConfig(FinanceTab.entries.toList(), order, hidden)
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PillConfig(FinanceTab.entries.toList()))

        // endregion

        // region Alerts
        val alertsPills: StateFlow<PillConfig<AlertFilter>> =
            combine(settings.alertsPillOrder, settings.alertsHiddenPills) { order, hidden ->
                PillConfig(AlertFilter.entries.toList(), order, hidden)
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PillConfig(AlertFilter.entries.toList()))

        // endregion

        // region Messages

        /**
         * The conversation selection-bar actions in the user's order (issue
         * #61), resolved by the same [PillConfig] as the pills - order only,
         * the hidden set is always empty, every action stays reachable.
         */
        val selectionActions: StateFlow<PillConfig<MessageSelectionAction>> =
            settings.messageSelectionActionOrder
                .map { order -> PillConfig(MessageSelectionAction.entries.toList(), order) }
                .stateIn(
                    viewModelScope,
                    SharingStarted.WhileSubscribed(5_000),
                    PillConfig(MessageSelectionAction.entries.toList()),
                )

        // endregion

        // region Otp
        fun setCodeArrivalMode(value: CodeArrivalMode) = launchIo { settings.setCodeArrivalMode(value) }

        fun setNeverCodesFromContacts(value: Boolean) = launchIo { settings.setNeverCodesFromContacts(value) }

        fun setMarkCodeMessagesRead(value: Boolean) = launchIo { settings.setMarkCodeMessagesRead(value) }

        fun setOtpAutoDeletePolicy(value: OtpAutoDeletePolicy) = launchIo { settings.setOtpAutoDeletePolicy(value) }

        fun setOtpDisplaySize(value: OtpDisplaySize) = launchIo { settings.setOtpDisplaySize(value) }

        // endregion

        // region Signature
        fun setSignature(value: String) = launchIo { settings.setSignature(value) }

        // endregion

        // region Backup

        /** Non-null while the directory picker is out for a frequency the user just requested. */
        private val pendingBackupFrequencyFlow = MutableStateFlow<BackupFrequency?>(null)
        val pendingBackupFrequency: StateFlow<BackupFrequency?> = pendingBackupFrequencyFlow

        /**
         * Frequency dialog selection: DAILY/WEEKLY only activate once a
         * backup directory is granted. With no directory yet, the setting is
         * NOT written - the screen launches the tree picker and the outcome
         * of [onBackupDirectoryPicked] decides.
         */
        fun requestBackupFrequency(value: BackupFrequency) {
            launchIo {
                val hasDirectory = uiPrefs.backupDirectoryUri.first() != null
                when (val outcome = BackupDirectoryGate.onFrequencySelected(value, hasDirectory)) {
                    is BackupDirectoryGate.FrequencyOutcome.Apply -> {
                        applyBackupFrequency(outcome.frequency)
                    }

                    is BackupDirectoryGate.FrequencyOutcome.NeedDirectory -> {
                        pendingBackupFrequencyFlow.value = outcome.pending
                    }
                }
            }
        }

        /**
         * Result of the SAF tree picker (the screen has already taken the
         * persistable permission for a non-null [treeUri]). A grant stores
         * the directory, clears any stale worker error, and activates the
         * pending frequency; a cancel leaves the frequency at OFF and tells
         * the user why.
         */
        fun onBackupDirectoryPicked(treeUri: String?) {
            val pending = pendingBackupFrequencyFlow.value
            pendingBackupFrequencyFlow.value = null
            val backupNowAfterPick = pendingBackupNowFlow.value
            pendingBackupNowFlow.value = false
            launchIo {
                when (val outcome = BackupDirectoryGate.onDirectoryPicked(treeUri != null, pending)) {
                    is BackupDirectoryGate.PickOutcome.ActivatePending -> {
                        uiPrefs.setBackupDirectoryUri(treeUri)
                        uiPrefs.setBackupDirectoryError(false)
                        applyBackupFrequency(outcome.frequency)
                    }

                    BackupDirectoryGate.PickOutcome.LocationUpdated -> {
                        uiPrefs.setBackupDirectoryUri(treeUri)
                        uiPrefs.setBackupDirectoryError(false)
                        if (backupNowAfterPick) {
                            BackupWorker.enqueueManual(workManager)
                            events.emit(SettingsEvent.BackupStarted)
                        }
                    }

                    BackupDirectoryGate.PickOutcome.RevertedToOff -> {
                        events.emit(SettingsEvent.BackupDirectoryDeclined)
                    }

                    BackupDirectoryGate.PickOutcome.Dismissed -> {
                        Unit
                    }
                }
            }
        }

        private suspend fun applyBackupFrequency(value: BackupFrequency) {
            uiPrefs.setBackupFrequency(value)
            // The setting is only honored if it actually drives the
            // schedule: OFF cancels the periodic work, DAILY/WEEKLY enqueue it.
            BackupWorker.applyFrequency(context, value)
        }

        // endregion

        // region Messages

        /**
         * Contact autocomplete for the block dialog's sender field, sharing
         * [ContactSuggestions] and compose's 200 ms debounce so both surfaces
         * behave identically. Blocking also accepts bare sender IDs
         * ("JIOPAY"), which simply match no contact - a pick is never
         * required. Without READ_CONTACTS the query fails soft to empty.
         */
        val senderSuggestions: StateFlow<List<ContactSuggestion>> =
            contactSuggestionFeed(senderQuery, contactSuggestions::search)
                .flowOn(ioDispatcher)
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

        fun onSenderQueryChange(value: String) {
            senderQuery.value = value
        }

        /** Clears the list after a pick (or when the dialog closes). */
        fun clearSenderSuggestions() {
            senderQuery.value = ""
        }

        fun blockSender(sender: String) = launchIo { senderBlocker.block(sender) }

        fun unblockSender(sender: String) = launchIo { senderBlocker.unblock(sender) }

        /**
         * Mutes [sender] through [SenderMuter] - the same path the inbox and
         * conversation overflows use. A blocked sender is refused and the
         * refusal is said out loud ([SettingsEvent.MuteRefusedBlocked]): a
         * silently ignored Add press would look like a bug.
         */
        fun muteSender(sender: String) =
            launchIo {
                if (!senderMuter.mute(sender)) events.emit(SettingsEvent.MuteRefusedBlocked)
            }

        fun unmuteSender(sender: String) = launchIo { senderMuter.unmute(sender) }

        /**
         * Adds a validated keyword (the dialog runs
         * [app.jubudu.data.prefs.BlockedKeywords.validate] before calling
         * this - blank/1-char keywords and the 100-keyword cap are refused
         * there with an honest message).
         */
        fun addBlockedKeyword(keyword: String) =
            launchIo {
                settings.setBlockedKeywords(settings.blockedKeywords.first() + keyword.trim())
            }

        fun removeBlockedKeyword(keyword: String) =
            launchIo {
                settings.setBlockedKeywords(settings.blockedKeywords.first() - keyword)
            }

        // endregion

        // region Backup

        /** True while the folder picker is out for a "Back up now" tap that had no folder yet. */
        private val pendingBackupNowFlow = MutableStateFlow(false)
        val pendingBackupNow: StateFlow<Boolean> = pendingBackupNowFlow

        /**
         * Settings > Backup > Back up now: writes an XML backup into the backup folder in the
         * background (progress and result are notifications). Without a folder the picker is
         * asked for first.
         */
        fun backupNow() {
            launchIo {
                if (uiPrefs.backupDirectoryUri.first() == null) {
                    pendingBackupNowFlow.value = true
                } else {
                    BackupWorker.enqueueManual(workManager)
                    events.emit(SettingsEvent.BackupStarted)
                }
            }
        }

        fun setBackupKeep(value: BackupKeep) = launchIo { settings.setBackupKeep(value) }

        fun setBackupIncludeAttachments(value: Boolean) = launchIo { settings.setBackupIncludeAttachments(value) }

        fun setBackupIncludeBin(value: Boolean) = launchIo { settings.setBackupIncludeBin(value) }

        /** Settings → Backup & restore → Back up settings. */
        fun backupSettingsTo(uri: Uri) {
            launchIo {
                busy.value = true
                try {
                    context.contentResolver.openOutputStream(uri)?.use { settingsBackupManager.exportTo(it) }
                    events.emit(SettingsEvent.SettingsBackupDone)
                } catch (e: Exception) {
                    Diag.e(TAG, "manual backup failed", e, flag("settings", true))
                    events.emit(SettingsEvent.SettingsBackupFailed)
                } finally {
                    busy.value = false
                }
            }
        }

        /**
         * Settings → Backup & restore → Restore settings. Applied values
         * take effect immediately: every settings Flow re-emits from the
         * DataStore write, so the theme flips live.
         */
        fun restoreSettingsFrom(uri: Uri) {
            launchIo {
                busy.value = true
                try {
                    val result =
                        context.contentResolver.openInputStream(uri)?.use { settingsBackupManager.importFrom(it) }
                    if (result != null) {
                        events.emit(SettingsEvent.SettingsRestoreDone(result))
                    } else {
                        events.emit(SettingsEvent.SettingsRestoreFailed)
                    }
                } catch (e: Exception) {
                    Diag.e(TAG, "restore failed", e, flag("settings", true))
                    events.emit(SettingsEvent.SettingsRestoreFailed)
                } finally {
                    busy.value = false
                }
            }
        }

        // endregion

        // region Messages

        /**
         * Settings → Sort: enqueues the re-categorization worker (unique,
         * KEEP - a tap while one is running is a no-op). Progress flows back
         * through [sortWorkInfo]; this ViewModel never runs the work itself.
         */
        fun sortInboxAgain() {
            RecategorizeWorker.enqueue(workManager)
        }

        /** Cancels a running re-sort; committed pages stay consistent. */
        fun cancelSort() {
            RecategorizeWorker.cancel(workManager)
        }

        // endregion

        // region Otp

        /**
         * Settings → OTP → Clear older OTPs: counts the matching messages
         * first. A non-empty match raises the confirmation dialog via
         * [pendingOtpClear]; an empty one reports straight to a snackbar.
         * Nothing is deleted (and nothing is persisted) until [confirmClearOtp].
         */
        fun requestClearOtp(range: ClearOtpRange) {
            launchIo {
                val cutoff = range.cutoffMs(System.currentTimeMillis())
                val count = messageRepository.countOtpOlderThan(cutoff)
                if (count == 0) {
                    events.emit(SettingsEvent.OtpClearEmpty)
                } else {
                    pendingOtpClearFlow.value = PendingOtpClear(range, cutoff, count)
                }
            }
        }

        /** Runs the confirmed one-shot OTP cleanup and reports how many were deleted. */
        fun confirmClearOtp() {
            val pending = pendingOtpClearFlow.value ?: return
            pendingOtpClearFlow.value = null
            launchIo {
                busy.value = true
                try {
                    val deleted = messageRepository.clearOtpOlderThan(pending.cutoffMs, toBin = settings.recycleBinEnabled.first())
                    events.emit(SettingsEvent.OtpCleared(deleted))
                } finally {
                    busy.value = false
                }
            }
        }

        fun dismissClearOtp() {
            pendingOtpClearFlow.value = null
        }

        // endregion

        // region Persian
        // endregion

        // region Codes
        // endregion

        private fun launchIo(block: suspend () -> Unit) {
            viewModelScope.launch(ioDispatcher) { block() }
        }

        private companion object {
            const val TAG = "Settings"
        }
    }
