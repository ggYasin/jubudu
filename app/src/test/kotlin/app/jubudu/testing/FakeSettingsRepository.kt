package app.jubudu.testing

import app.jubudu.data.prefs.SettingsRepository
import app.jubudu.domain.calendar.CalendarSystem
import app.jubudu.domain.calendar.ShamsiDigits
import app.jubudu.domain.calendar.ShamsiMonthNames
import app.jubudu.domain.model.BackupKeep
import app.jubudu.domain.model.BinRetention
import app.jubudu.domain.model.Category
import app.jubudu.domain.model.CodeArrivalMode
import app.jubudu.domain.model.DelayedSendDelay
import app.jubudu.domain.model.EnabledSections
import app.jubudu.domain.model.FinanceTab
import app.jubudu.domain.model.InboxPill
import app.jubudu.domain.model.IranUnit
import app.jubudu.domain.model.ListDensity
import app.jubudu.domain.model.LogoBackground
import app.jubudu.domain.model.MessageSortOrder
import app.jubudu.domain.model.MessageTextSize
import app.jubudu.domain.model.NotificationAction
import app.jubudu.domain.model.OtpAutoDeletePolicy
import app.jubudu.domain.model.OtpDisplaySize
import app.jubudu.domain.model.PillIcon
import app.jubudu.domain.model.RowTimeStyle
import app.jubudu.domain.model.StartDestination
import app.jubudu.domain.model.SwipeAction
import app.jubudu.domain.model.SwipeDeadZone
import app.jubudu.domain.model.ThemeMode
import app.jubudu.domain.model.TimeFormat
import app.jubudu.domain.model.ViewOptions
import app.jubudu.ui.alerts.AlertFilter
import app.jubudu.ui.conversation.MessageSelectionAction
import kotlinx.coroutines.flow.MutableStateFlow

/** In-memory [SettingsRepository] for view-model tests. */
open class FakeSettingsRepository : SettingsRepository {
    // region Appearance
    override val theme = MutableStateFlow(ThemeMode.SYSTEM)

    override suspend fun setTheme(value: ThemeMode) = Unit

    // endregion

    // region Otp
    override val codeArrivalMode = MutableStateFlow(CodeArrivalMode.DEFAULT)

    override suspend fun setCodeArrivalMode(value: CodeArrivalMode) = Unit

    override val neverCodesFromContacts = MutableStateFlow(true)

    override suspend fun setNeverCodesFromContacts(value: Boolean) = Unit

    override val markCodeMessagesRead = MutableStateFlow(false)

    override suspend fun setMarkCodeMessagesRead(value: Boolean) = Unit

    override val otpAutoDeletePolicy = MutableStateFlow(OtpAutoDeletePolicy.NEVER)

    override suspend fun setOtpAutoDeletePolicy(value: OtpAutoDeletePolicy) = Unit

    override val otpDisplaySize = MutableStateFlow(OtpDisplaySize.DEFAULT)

    override suspend fun setOtpDisplaySize(value: OtpDisplaySize) {
        otpDisplaySize.value = value
    }

    // endregion

    // region Messages
    override val showTransactionDetails = MutableStateFlow(false)

    override suspend fun setShowTransactionDetails(value: Boolean) {
        showTransactionDetails.value = value
    }

    override val messageSortOrder = MutableStateFlow(MessageSortOrder.RECEIVED)

    override suspend fun setMessageSortOrder(value: MessageSortOrder) {
        messageSortOrder.value = value
    }

    override val recycleBinEnabled = MutableStateFlow(true)

    override suspend fun setRecycleBinEnabled(value: Boolean) {
        recycleBinEnabled.value = value
    }

    override val binRetention = MutableStateFlow(BinRetention.DEFAULT)

    override suspend fun setBinRetention(value: BinRetention) {
        binRetention.value = value
    }

    override val keepProviderMessages = MutableStateFlow(true)

    override suspend fun setKeepProviderMessages(value: Boolean) {
        keepProviderMessages.value = value
    }

    override val mmsSendingEnabled = MutableStateFlow(true)

    override suspend fun setMmsSendingEnabled(value: Boolean) = Unit

    override val delayedSendEnabled = MutableStateFlow(false)

    override suspend fun setDelayedSendEnabled(value: Boolean) {
        delayedSendEnabled.value = value
    }

    override val delayedSendDelay = MutableStateFlow(DelayedSendDelay.DEFAULT)

    override suspend fun setDelayedSendDelay(value: DelayedSendDelay) {
        delayedSendDelay.value = value
    }

    // endregion

    // region Finance
    override val showBalance = MutableStateFlow(true)

    override suspend fun setShowBalance(value: Boolean) {
        showBalance.value = value
    }

    // endregion

    // region Signature
    override val signature = MutableStateFlow("")

    override suspend fun setSignature(value: String) = Unit

    // endregion

    override val onboardingComplete = MutableStateFlow(true)

    override suspend fun setOnboardingComplete(value: Boolean) = Unit

    override val scheduleSendTipShown = MutableStateFlow(false)

    override suspend fun setScheduleSendTipShown(value: Boolean) {
        scheduleSendTipShown.value = value
    }

    // region Appearance
    override val showRichAvatars = MutableStateFlow(true)

    override suspend fun setShowRichAvatars(value: Boolean) {
        showRichAvatars.value = value
    }

    // endregion

    // region Notifications
    override val notificationActions = MutableStateFlow(emptySet<NotificationAction>())

    override suspend fun setNotificationActions(value: Set<NotificationAction>) = Unit

    // endregion

    // region Inbox
    override val swipeActionsEnabled = MutableStateFlow(true)

    override suspend fun setSwipeActionsEnabled(value: Boolean) {
        swipeActionsEnabled.value = value
    }

    override val swipeActionStart = MutableStateFlow(SwipeAction.ARCHIVE)

    override suspend fun setSwipeActionStart(value: SwipeAction) = Unit

    override val swipeActionEnd = MutableStateFlow(SwipeAction.DELETE)

    override suspend fun setSwipeActionEnd(value: SwipeAction) = Unit

    override val swipeDeadZone = MutableStateFlow(SwipeDeadZone.DEFAULT)

    override suspend fun setSwipeDeadZone(value: SwipeDeadZone) = Unit

    // endregion

    // region Startup
    override val defaultDestination = MutableStateFlow(StartDestination.INBOX)

    override suspend fun setDefaultDestination(value: StartDestination) = Unit

    // endregion

    override val enabledSections = MutableStateFlow(EnabledSections())

    // region Inbox
    override suspend fun setInboxSectionEnabled(value: Boolean) {
        enabledSections.value = enabledSections.value.copy(inbox = value)
    }

    // endregion

    // region Finance
    override suspend fun setFinanceSectionEnabled(value: Boolean) {
        enabledSections.value = enabledSections.value.copy(finance = value)
    }

    // endregion

    // region Alerts
    override suspend fun setAlertsSectionEnabled(value: Boolean) {
        enabledSections.value = enabledSections.value.copy(alerts = value)
    }

    // endregion

    // region Inbox
    override val defaultInboxFilter = MutableStateFlow<Category?>(null)

    override suspend fun setDefaultInboxFilter(value: Category?) = Unit

    // endregion

    // region Finance
    override val defaultFinanceFilter = MutableStateFlow(FinanceTab.ACCOUNTS)

    override suspend fun setDefaultFinanceFilter(value: FinanceTab) {
        defaultFinanceFilter.value = value
    }

    override val financeCurrency = MutableStateFlow<String?>(null)

    override suspend fun setFinanceCurrency(value: String?) {
        financeCurrency.value = value
    }

    override val financeDisplayUnit = MutableStateFlow(IranUnit.TOMAN)

    override suspend fun setFinanceDisplayUnit(value: IranUnit) {
        financeDisplayUnit.value = value
    }

    // endregion

    // region Notifications
    override val transactionNotifications = MutableStateFlow(true)

    override suspend fun setTransactionNotifications(value: Boolean) = Unit

    // endregion

    // region Messages
    override val conversationShortcuts = MutableStateFlow(true)

    override suspend fun setConversationShortcuts(value: Boolean) {
        conversationShortcuts.value = value
    }

    override val directCall = MutableStateFlow(false)

    override suspend fun setDirectCall(value: Boolean) {
        directCall.value = value
    }

    // endregion

    // region Appearance
    override val logoBackground = MutableStateFlow(LogoBackground.WHITE)

    override suspend fun setLogoBackground(value: LogoBackground) = Unit

    override val viewOptions = MutableStateFlow(ViewOptions())

    override suspend fun setListDensity(value: ListDensity) {
        viewOptions.value = viewOptions.value.copy(density = value)
    }

    override suspend fun setPreviewLines(value: Int) {
        viewOptions.value = viewOptions.value.copy(previewLines = value)
    }

    override suspend fun setShowAvatars(value: Boolean) {
        viewOptions.value = viewOptions.value.copy(showAvatars = value)
    }

    override suspend fun setShowCategoryTag(value: Boolean) {
        viewOptions.value = viewOptions.value.copy(showCategoryTag = value)
    }

    override suspend fun setHighlightAmounts(value: Boolean) {
        viewOptions.value = viewOptions.value.copy(highlight = value)
    }

    override suspend fun setRowTimeStyle(value: RowTimeStyle) {
        viewOptions.value = viewOptions.value.copy(timeStyle = value)
    }

    override val messageTextSize = MutableStateFlow(MessageTextSize.DEFAULT)

    override suspend fun setMessageTextSize(value: MessageTextSize) {
        messageTextSize.value = value
    }

    override val timeFormat = MutableStateFlow(TimeFormat.SYSTEM)

    override suspend fun setTimeFormat(value: TimeFormat) {
        timeFormat.value = value
    }

    override val calendarSystem = MutableStateFlow(CalendarSystem.GREGORIAN)

    override suspend fun setCalendarSystem(value: CalendarSystem) {
        calendarSystem.value = value
    }

    override suspend fun toggleCalendarSystem(): CalendarSystem {
        val next = if (calendarSystem.value == CalendarSystem.GREGORIAN) CalendarSystem.SHAMSI else CalendarSystem.GREGORIAN
        calendarSystem.value = next
        return next
    }

    override val dateTapSwitchesCalendar = MutableStateFlow(true)

    override suspend fun setDateTapSwitchesCalendar(value: Boolean) {
        dateTapSwitchesCalendar.value = value
    }

    override val shamsiMonthNames = MutableStateFlow(ShamsiMonthNames.LATIN)

    override suspend fun setShamsiMonthNames(value: ShamsiMonthNames) {
        shamsiMonthNames.value = value
    }

    override val shamsiDigits = MutableStateFlow(ShamsiDigits.ASCII)

    override suspend fun setShamsiDigits(value: ShamsiDigits) {
        shamsiDigits.value = value
    }

    // endregion

    // region Inbox
    override val inboxPillOrder = MutableStateFlow(InboxPill.entries.toList())

    override suspend fun setInboxPillOrder(value: List<InboxPill>) = Unit

    override val inboxHiddenPills = MutableStateFlow(emptySet<InboxPill>())

    override suspend fun setInboxHiddenPills(value: Set<InboxPill>) {
        inboxHiddenPills.value = value
    }

    override val inboxPillNames = MutableStateFlow(emptyMap<InboxPill, String>())

    override suspend fun setInboxPillNames(value: Map<InboxPill, String>) {
        inboxPillNames.value = value
    }

    override val inboxPillIcons = MutableStateFlow(emptyMap<InboxPill, PillIcon>())

    override suspend fun setInboxPillIcons(value: Map<InboxPill, PillIcon>) {
        inboxPillIcons.value = value
    }

    override val swipeBetweenCategories = MutableStateFlow(true)

    override suspend fun setSwipeBetweenCategories(value: Boolean) {
        swipeBetweenCategories.value = value
    }

    override val inboxTabsAtBottom = MutableStateFlow(false)

    override suspend fun setInboxTabsAtBottom(value: Boolean) {
        inboxTabsAtBottom.value = value
    }

    override val inboxUnreadToggle = MutableStateFlow(true)

    override suspend fun setInboxUnreadToggle(value: Boolean) = Unit

    // endregion

    // region Finance
    override val financePillOrder = MutableStateFlow(FinanceTab.entries.toList())

    override suspend fun setFinancePillOrder(value: List<FinanceTab>) = Unit

    override val financeHiddenPills = MutableStateFlow(emptySet<FinanceTab>())

    override suspend fun setFinanceHiddenPills(value: Set<FinanceTab>) {
        financeHiddenPills.value = value
    }

    // endregion

    // region Alerts
    override val alertsPillOrder = MutableStateFlow(AlertFilter.entries.toList())

    override suspend fun setAlertsPillOrder(value: List<AlertFilter>) = Unit

    override val alertsHiddenPills = MutableStateFlow(emptySet<AlertFilter>())

    override suspend fun setAlertsHiddenPills(value: Set<AlertFilter>) {
        alertsHiddenPills.value = value
    }

    // endregion

    // region Messages
    override val messageSelectionActionOrder = MutableStateFlow(MessageSelectionAction.entries.toList())

    override suspend fun setMessageSelectionActionOrder(value: List<MessageSelectionAction>) {
        messageSelectionActionOrder.value = value
    }

    override val blockedKeywords = MutableStateFlow(emptySet<String>())

    override suspend fun setBlockedKeywords(value: Set<String>) {
        blockedKeywords.value = value
    }

    override val blockedSenders = MutableStateFlow(emptySet<String>())

    override suspend fun setBlockedSenders(value: Set<String>) {
        blockedSenders.value = value
    }

    override val mutedSenders = MutableStateFlow(emptySet<String>())

    override suspend fun setMutedSenders(value: Set<String>) {
        mutedSenders.value = value
    }

    // endregion

    // region Otp
    override val otpAutoDeleteLastCutoff = MutableStateFlow(0L)

    override suspend fun setOtpAutoDeleteLastCutoff(value: Long) {
        otpAutoDeleteLastCutoff.value = value
    }

    override val handledOtpMessageId = MutableStateFlow(0L)

    override suspend fun setHandledOtpMessageId(value: Long) {
        handledOtpMessageId.value = value
    }

    // endregion

    // region Messages
    override val lastSortedVersionCode = MutableStateFlow(0)

    override suspend fun setLastSortedVersionCode(value: Int) {
        lastSortedVersionCode.value = value
    }
    // endregion

    // region Backup
    override val backupKeep = MutableStateFlow(BackupKeep.DEFAULT)

    override suspend fun setBackupKeep(value: BackupKeep) {
        backupKeep.value = value
    }

    override val backupIncludeAttachments = MutableStateFlow(true)

    override suspend fun setBackupIncludeAttachments(value: Boolean) {
        backupIncludeAttachments.value = value
    }

    override val backupIncludeBin = MutableStateFlow(true)

    override suspend fun setBackupIncludeBin(value: Boolean) {
        backupIncludeBin.value = value
    }
    // endregion

    // region Persian
    // endregion

    // region Codes
    // endregion
}
