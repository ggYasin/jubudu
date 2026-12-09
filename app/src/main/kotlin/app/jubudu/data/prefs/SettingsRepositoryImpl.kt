package app.jubudu.data.prefs

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import app.jubudu.domain.calendar.CalendarSystem
import app.jubudu.domain.calendar.ShamsiDigits
import app.jubudu.domain.calendar.ShamsiMonthNames
import app.jubudu.domain.model.BackupKeep
import app.jubudu.domain.model.BinRetention
import app.jubudu.domain.model.Category
import app.jubudu.domain.model.CategoryBehaviour
import app.jubudu.domain.model.CategoryBehaviours
import app.jubudu.domain.model.CodeArrivalMode
import app.jubudu.domain.model.CurrencyCatalog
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
import app.jubudu.domain.model.PillAppearance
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Default [SettingsRepository] over a Preferences [DataStore]. */
class SettingsRepositoryImpl(
    private val dataStore: DataStore<Preferences>,
) : SettingsRepository {
    // region Appearance
    override val theme: Flow<ThemeMode> =
        dataStore.data.map { it[KEY_THEME].toEnum(ThemeMode.SYSTEM) }

    override suspend fun setTheme(value: ThemeMode) {
        dataStore.edit { it[KEY_THEME] = value.name }
    }

    // endregion

    // region Otp
    override val codeArrivalMode: Flow<CodeArrivalMode> =
        // One-time migration by reading: a device that never chose a mode but
        // has the old boolean keeps its choice (true = copy and notify,
        // false = off). The new key wins once present; the setter drops the
        // old one.
        dataStore.data.map { prefs ->
            val stored = prefs[KEY_CODE_ARRIVAL_MODE]
            val legacy = prefs[KEY_OTP_AUTO_COPY]
            when {
                stored != null -> CodeArrivalMode.fromStored(stored)
                legacy != null -> CodeArrivalMode.fromLegacyAutoCopy(legacy)
                else -> CodeArrivalMode.DEFAULT
            }
        }

    override suspend fun setCodeArrivalMode(value: CodeArrivalMode) {
        dataStore.edit {
            it[KEY_CODE_ARRIVAL_MODE] = value.name
            it.remove(KEY_OTP_AUTO_COPY)
        }
    }

    override val neverCodesFromContacts: Flow<Boolean> =
        dataStore.data.map { it[KEY_NEVER_CODES_FROM_CONTACTS] ?: true }

    override suspend fun setNeverCodesFromContacts(value: Boolean) {
        dataStore.edit { it[KEY_NEVER_CODES_FROM_CONTACTS] = value }
    }

    override val markCodeMessagesRead: Flow<Boolean> =
        dataStore.data.map { it[KEY_MARK_CODE_MESSAGES_READ] ?: true }

    override suspend fun setMarkCodeMessagesRead(value: Boolean) {
        dataStore.edit { it[KEY_MARK_CODE_MESSAGES_READ] = value }
    }

    override val otpAutoDeletePolicy: Flow<OtpAutoDeletePolicy> =
        dataStore.data.map { it[KEY_OTP_AUTO_DELETE].toEnum(OtpAutoDeletePolicy.NEVER) }

    override suspend fun setOtpAutoDeletePolicy(value: OtpAutoDeletePolicy) {
        dataStore.edit { it[KEY_OTP_AUTO_DELETE] = value.name }
    }

    override val otpDisplaySize: Flow<OtpDisplaySize> =
        // fromStored migrates legacy values ("DEFAULT", lettered options) in
        // place; nothing is rewritten until the user picks a new option.
        dataStore.data.map { OtpDisplaySize.fromStored(it[KEY_OTP_DISPLAY_SIZE]) }

    override suspend fun setOtpDisplaySize(value: OtpDisplaySize) {
        dataStore.edit { it[KEY_OTP_DISPLAY_SIZE] = value.name }
    }

    // endregion

    // region Messages
    override val showTransactionDetails: Flow<Boolean> =
        // Off by default. The fallback is synthesised at read time and never
        // written: the key lands on disk only through setShowTransactionDetails
        // (the Settings toggle) or a settings-backup restore, so an absent
        // key means "never chosen" and an explicit true from before the
        // default flipped keeps the card on.
        dataStore.data.map { it[KEY_SHOW_TRANSACTION_DETAILS] ?: false }

    override suspend fun setShowTransactionDetails(value: Boolean) {
        dataStore.edit { it[KEY_SHOW_TRANSACTION_DETAILS] = value }
    }

    override val messageSortOrder: Flow<MessageSortOrder> =
        dataStore.data.map { it[KEY_MESSAGE_SORT_ORDER].toEnum(MessageSortOrder.RECEIVED) }

    override suspend fun setMessageSortOrder(value: MessageSortOrder) {
        dataStore.edit { it[KEY_MESSAGE_SORT_ORDER] = value.name }
    }

    override val recycleBinEnabled: Flow<Boolean> =
        dataStore.data.map { it[KEY_RECYCLE_BIN_ENABLED] ?: true }

    override suspend fun setRecycleBinEnabled(value: Boolean) {
        dataStore.edit { it[KEY_RECYCLE_BIN_ENABLED] = value }
    }

    override val binRetention: Flow<BinRetention> =
        dataStore.data.map { it[KEY_BIN_RETENTION].toEnum(BinRetention.DEFAULT) }

    override suspend fun setBinRetention(value: BinRetention) {
        dataStore.edit { it[KEY_BIN_RETENTION] = value.name }
    }

    override val keepProviderMessages: Flow<Boolean> =
        dataStore.data.map { it[KEY_KEEP_PROVIDER_MESSAGES] ?: true }

    override suspend fun setKeepProviderMessages(value: Boolean) {
        dataStore.edit { it[KEY_KEEP_PROVIDER_MESSAGES] = value }
    }

    // endregion

    // region Finance
    override val showBalance: Flow<Boolean> =
        dataStore.data.map { it[KEY_SHOW_BALANCE] ?: false }

    override suspend fun setShowBalance(value: Boolean) {
        dataStore.edit { it[KEY_SHOW_BALANCE] = value }
    }

    // endregion

    // region Messages
    override val delayedSendEnabled: Flow<Boolean> =
        dataStore.data.map { it[KEY_DELAYED_SEND_ENABLED] ?: false }

    override suspend fun setDelayedSendEnabled(value: Boolean) {
        dataStore.edit { it[KEY_DELAYED_SEND_ENABLED] = value }
    }

    override val delayedSendDelay: Flow<DelayedSendDelay> =
        dataStore.data.map { it[KEY_DELAYED_SEND_DELAY].toEnum(DelayedSendDelay.DEFAULT) }

    override val mmsSendingEnabled: Flow<Boolean> =
        dataStore.data.map { it[KEY_MMS_SENDING_ENABLED] ?: true }

    override suspend fun setMmsSendingEnabled(value: Boolean) {
        dataStore.edit { it[KEY_MMS_SENDING_ENABLED] = value }
    }

    override suspend fun setDelayedSendDelay(value: DelayedSendDelay) {
        dataStore.edit { it[KEY_DELAYED_SEND_DELAY] = value.name }
    }

    // endregion

    // region Signature
    override val signature: Flow<String> =
        dataStore.data.map { it[KEY_SIGNATURE].orEmpty() }

    override suspend fun setSignature(value: String) {
        dataStore.edit { it[KEY_SIGNATURE] = value }
    }

    // endregion

    override val onboardingComplete: Flow<Boolean> =
        dataStore.data.map { it[KEY_ONBOARDING_COMPLETE] ?: false }

    override suspend fun setOnboardingComplete(value: Boolean) {
        dataStore.edit {
            val firstCompletion = value && it[KEY_ONBOARDING_COMPLETE] != true
            if (firstCompletion && it[KEY_ALERTS_SECTION_ENABLED] == null) {
                it[KEY_ALERTS_SECTION_ENABLED] = false
            }
            it[KEY_ONBOARDING_COMPLETE] = value
        }
    }

    // region Appearance
    override val showRichAvatars: Flow<Boolean> =
        dataStore.data.map { it[KEY_SHOW_RICH_AVATARS] ?: true }

    override suspend fun setShowRichAvatars(value: Boolean) {
        dataStore.edit { it[KEY_SHOW_RICH_AVATARS] = value }
    }

    // endregion

    // region Notifications
    override val notificationActions: Flow<Set<NotificationAction>> =
        dataStore.data.map { prefs ->
            prefs[KEY_NOTIFICATION_ACTIONS]?.let { stored ->
                stored
                    .mapNotNull { name ->
                        NotificationAction.entries.firstOrNull { it.name == name }
                    }.toSet()
            } ?: DEFAULT_NOTIFICATION_ACTIONS
        }

    override val categoryBehaviours: Flow<Map<Category, CategoryBehaviour>> =
        dataStore.data.map { prefs -> CategoryBehaviours.decode(prefs[KEY_CATEGORY_BEHAVIOURS]) }

    override suspend fun setCategoryBehaviour(
        category: Category,
        behaviour: CategoryBehaviour,
    ) {
        dataStore.edit { prefs ->
            val all = CategoryBehaviours.decode(prefs[KEY_CATEGORY_BEHAVIOURS]) + (category to behaviour)
            val encoded = CategoryBehaviours.encode(all)
            if (encoded.isEmpty()) prefs.remove(KEY_CATEGORY_BEHAVIOURS) else prefs[KEY_CATEGORY_BEHAVIOURS] = encoded
        }
    }

    override suspend fun setNotificationActions(value: Set<NotificationAction>) {
        dataStore.edit { prefs ->
            prefs[KEY_NOTIFICATION_ACTIONS] = value.map { it.name }.toSet()
        }
    }

    // endregion

    // region Inbox
    override val swipeActionsEnabled: Flow<Boolean> =
        dataStore.data.map { it[KEY_SWIPE_ACTIONS_ENABLED] ?: true }

    override suspend fun setSwipeActionsEnabled(value: Boolean) {
        dataStore.edit { it[KEY_SWIPE_ACTIONS_ENABLED] = value }
    }

    override val swipeActionStart: Flow<SwipeAction> =
        dataStore.data.map { it[KEY_SWIPE_ACTION_START].toEnum(SwipeAction.ARCHIVE) }

    override suspend fun setSwipeActionStart(value: SwipeAction) {
        dataStore.edit { it[KEY_SWIPE_ACTION_START] = value.name }
    }

    override val swipeActionEnd: Flow<SwipeAction> =
        dataStore.data.map { it[KEY_SWIPE_ACTION_END].toEnum(SwipeAction.DELETE) }

    override suspend fun setSwipeActionEnd(value: SwipeAction) {
        dataStore.edit { it[KEY_SWIPE_ACTION_END] = value.name }
    }

    override val swipeDeadZone: Flow<SwipeDeadZone> =
        // decode is lenient: anything malformed falls back to the default
        // (off), matching how other readers treat unknown stored values.
        dataStore.data.map { SwipeDeadZone.decode(it[KEY_SWIPE_DEAD_ZONE]) }

    override suspend fun setSwipeDeadZone(value: SwipeDeadZone) {
        dataStore.edit { it[KEY_SWIPE_DEAD_ZONE] = value.encode() }
    }

    // endregion

    // region Startup
    override val defaultDestination: Flow<StartDestination> =
        dataStore.data.map { it[KEY_DEFAULT_DESTINATION].toEnum(StartDestination.INBOX) }

    override suspend fun setDefaultDestination(value: StartDestination) {
        dataStore.edit { it[KEY_DEFAULT_DESTINATION] = value.name }
    }

    // endregion

    override val enabledSections: Flow<EnabledSections> =
        dataStore.data.map {
            EnabledSections.from(
                inbox = it[KEY_INBOX_SECTION_ENABLED] ?: true,
                finance = it[KEY_FINANCE_SECTION_ENABLED] ?: true,
                // New installs start without the Alerts tab (written at onboarding); installs that already finished onboarding keep it.
                alerts = it[KEY_ALERTS_SECTION_ENABLED] ?: (it[KEY_ONBOARDING_COMPLETE] == true),
            )
        }

    // region Inbox
    override suspend fun setInboxSectionEnabled(value: Boolean) {
        dataStore.edit { it[KEY_INBOX_SECTION_ENABLED] = value }
    }

    // endregion

    // region Finance
    override suspend fun setFinanceSectionEnabled(value: Boolean) {
        dataStore.edit { it[KEY_FINANCE_SECTION_ENABLED] = value }
    }

    // endregion

    // region Alerts
    override suspend fun setAlertsSectionEnabled(value: Boolean) {
        dataStore.edit { it[KEY_ALERTS_SECTION_ENABLED] = value }
    }

    // endregion

    // region Inbox
    override val defaultInboxFilter: Flow<Category?> =
        dataStore.data.map { prefs ->
            when (val stored = prefs[KEY_DEFAULT_INBOX_FILTER]) {
                // Absent key = the user never chose a default. The old
                // "Important" default was synthesized right here at read time
                // and never written to disk, so an absent key is reliably
                // distinguishable from an explicit Settings choice: existing
                // installs that merely inherited "Important" are fixed by
                // this line alone, with no stored-data migration, while a
                // stored "IMPORTANT" (only ever written by a deliberate
                // Settings tap or a backup restore of one) is preserved.
                null -> null

                FILTER_ALL -> null

                // Unknown value: intent is unrecoverable, fall back to the
                // default (All), matching the lenient-decode convention.
                else -> Category.entries.firstOrNull { it.name == stored }
            }
        }

    override suspend fun setDefaultInboxFilter(value: Category?) {
        dataStore.edit { it[KEY_DEFAULT_INBOX_FILTER] = value?.name ?: FILTER_ALL }
    }

    // endregion

    // region Finance
    override val defaultFinanceFilter: Flow<FinanceTab> =
        dataStore.data.map { it[KEY_DEFAULT_FINANCE_FILTER].toEnum(FinanceTab.ACCOUNTS) }

    override suspend fun setDefaultFinanceFilter(value: FinanceTab) {
        dataStore.edit { it[KEY_DEFAULT_FINANCE_FILTER] = value.name }
    }

    override val financeCurrency: Flow<String?> =
        dataStore.data.map { prefs ->
            // Stored as the ISO code, or AUTO_CURRENCY for automatic detection.
            // Only codes the catalog knows are honoured; anything else (a
            // hand-edited backup) heals to automatic rather than forcing a
            // currency the formatter cannot describe.
            prefs[KEY_FINANCE_CURRENCY]
                ?.takeIf { it != AUTO_CURRENCY && CurrencyCatalog.isKnown(it) }
                ?.uppercase()
        }

    override suspend fun setFinanceCurrency(value: String?) {
        dataStore.edit { it[KEY_FINANCE_CURRENCY] = value?.uppercase() ?: AUTO_CURRENCY }
    }

    override val financeDisplayUnit: Flow<IranUnit> =
        dataStore.data.map { it[KEY_FINANCE_DISPLAY_UNIT].toEnum(IranUnit.TOMAN) }

    override suspend fun setFinanceDisplayUnit(value: IranUnit) {
        dataStore.edit { it[KEY_FINANCE_DISPLAY_UNIT] = value.name }
    }

    // endregion

    // region Notifications
    override val transactionNotifications: Flow<Boolean> =
        dataStore.data.map { it[KEY_TRANSACTION_NOTIFICATIONS] ?: true }

    override suspend fun setTransactionNotifications(value: Boolean) {
        dataStore.edit { it[KEY_TRANSACTION_NOTIFICATIONS] = value }
    }

    // endregion

    // region Messages
    override val conversationShortcuts: Flow<Boolean> =
        dataStore.data.map { it[KEY_CONVERSATION_SHORTCUTS] ?: true }

    override suspend fun setConversationShortcuts(value: Boolean) {
        dataStore.edit { it[KEY_CONVERSATION_SHORTCUTS] = value }
    }

    override val directCall: Flow<Boolean> =
        dataStore.data.map { it[KEY_DIRECT_CALL] ?: false }

    override suspend fun setDirectCall(value: Boolean) {
        dataStore.edit { it[KEY_DIRECT_CALL] = value }
    }

    // endregion

    // region Appearance
    override val logoBackground: Flow<LogoBackground> =
        dataStore.data.map { it[KEY_LOGO_BACKGROUND].toEnum(LogoBackground.NONE) }

    override suspend fun setLogoBackground(value: LogoBackground) {
        dataStore.edit { it[KEY_LOGO_BACKGROUND] = value.name }
    }

    override val messageTextSize: Flow<MessageTextSize> =
        dataStore.data.map { it[KEY_MESSAGE_TEXT_SIZE].toEnum(MessageTextSize.DEFAULT) }

    override suspend fun setMessageTextSize(value: MessageTextSize) {
        dataStore.edit { it[KEY_MESSAGE_TEXT_SIZE] = value.name }
    }

    override val viewOptions: Flow<ViewOptions> =
        dataStore.data.map {
            val d = ViewOptions()
            ViewOptions(
                density = it[KEY_VIEW_DENSITY].toEnum(d.density),
                previewLines = (it[KEY_VIEW_PREVIEW_LINES]?.toIntOrNull() ?: d.previewLines).coerceIn(1, 2),
                showAvatars = it[KEY_VIEW_AVATARS] ?: d.showAvatars,
                showCategoryTag = it[KEY_VIEW_CATEGORY_TAG] ?: d.showCategoryTag,
                highlight = it[KEY_VIEW_HIGHLIGHT] ?: d.highlight,
                timeStyle = it[KEY_VIEW_TIME_STYLE].toEnum(d.timeStyle),
            )
        }

    override suspend fun setListDensity(value: ListDensity) {
        dataStore.edit { it[KEY_VIEW_DENSITY] = value.name }
    }

    override suspend fun setPreviewLines(value: Int) {
        dataStore.edit { it[KEY_VIEW_PREVIEW_LINES] = value.coerceIn(1, 2).toString() }
    }

    override suspend fun setShowAvatars(value: Boolean) {
        dataStore.edit { it[KEY_VIEW_AVATARS] = value }
    }

    override suspend fun setShowCategoryTag(value: Boolean) {
        dataStore.edit { it[KEY_VIEW_CATEGORY_TAG] = value }
    }

    override suspend fun setHighlightAmounts(value: Boolean) {
        dataStore.edit { it[KEY_VIEW_HIGHLIGHT] = value }
    }

    override suspend fun setRowTimeStyle(value: RowTimeStyle) {
        dataStore.edit { it[KEY_VIEW_TIME_STYLE] = value.name }
    }

    override val timeFormat: Flow<TimeFormat> =
        dataStore.data.map { it[KEY_TIME_FORMAT].toEnum(TimeFormat.SYSTEM) }

    override suspend fun setTimeFormat(value: TimeFormat) {
        dataStore.edit { it[KEY_TIME_FORMAT] = value.name }
    }

    override val calendarSystem: Flow<CalendarSystem> =
        dataStore.data.map { it[KEY_CALENDAR_SYSTEM].toEnum(CalendarSystem.GREGORIAN) }

    override suspend fun setCalendarSystem(value: CalendarSystem) {
        dataStore.edit { it[KEY_CALENDAR_SYSTEM] = value.name }
    }

    override suspend fun toggleCalendarSystem(): CalendarSystem {
        var result = CalendarSystem.GREGORIAN
        dataStore.edit { prefs ->
            result =
                when (prefs[KEY_CALENDAR_SYSTEM].toEnum(CalendarSystem.GREGORIAN)) {
                    CalendarSystem.GREGORIAN -> CalendarSystem.SHAMSI
                    CalendarSystem.SHAMSI -> CalendarSystem.GREGORIAN
                }
            prefs[KEY_CALENDAR_SYSTEM] = result.name
        }
        return result
    }

    override val dateTapSwitchesCalendar: Flow<Boolean> =
        dataStore.data.map { it[KEY_DATE_TAP_SWITCHES_CALENDAR] ?: true }

    override suspend fun setDateTapSwitchesCalendar(value: Boolean) {
        dataStore.edit { it[KEY_DATE_TAP_SWITCHES_CALENDAR] = value }
    }

    override val shamsiMonthNames: Flow<ShamsiMonthNames> =
        dataStore.data.map { it[KEY_SHAMSI_MONTH_NAMES].toEnum(ShamsiMonthNames.LATIN) }

    override suspend fun setShamsiMonthNames(value: ShamsiMonthNames) {
        dataStore.edit { it[KEY_SHAMSI_MONTH_NAMES] = value.name }
    }

    override val shamsiDigits: Flow<ShamsiDigits> =
        dataStore.data.map { it[KEY_SHAMSI_DIGITS].toEnum(ShamsiDigits.ASCII) }

    override suspend fun setShamsiDigits(value: ShamsiDigits) {
        dataStore.edit { it[KEY_SHAMSI_DIGITS] = value.name }
    }

    // endregion

    override val scheduleSendTipShown: Flow<Boolean> =
        dataStore.data.map { it[KEY_SCHEDULE_SEND_TIP_SHOWN] ?: false }

    override suspend fun setScheduleSendTipShown(value: Boolean) {
        dataStore.edit { it[KEY_SCHEDULE_SEND_TIP_SHOWN] = value }
    }

    // region Otp
    override val otpAutoDeleteLastCutoff: Flow<Long> =
        dataStore.data.map { it[KEY_OTP_AUTO_DELETE_LAST_CUTOFF] ?: 0L }

    override suspend fun setOtpAutoDeleteLastCutoff(value: Long) {
        dataStore.edit { it[KEY_OTP_AUTO_DELETE_LAST_CUTOFF] = value }
    }

    override val handledOtpMessageId: Flow<Long> =
        dataStore.data.map { it[KEY_HANDLED_OTP_MESSAGE_ID] ?: 0L }

    override suspend fun setHandledOtpMessageId(value: Long) {
        dataStore.edit { it[KEY_HANDLED_OTP_MESSAGE_ID] = value }
    }

    // endregion

    // region Inbox
    override val inboxPillOrder: Flow<List<InboxPill>> =
        dataStore.data.map { it[KEY_INBOX_PILL_ORDER].toEnumOrder() }

    override suspend fun setInboxPillOrder(value: List<InboxPill>) {
        dataStore.edit { it[KEY_INBOX_PILL_ORDER] = value.toStoredOrder() }
    }

    override val inboxHiddenPills: Flow<Set<InboxPill>> =
        dataStore.data.map { it[KEY_INBOX_HIDDEN_PILLS].toHiddenPills() }

    override suspend fun setInboxHiddenPills(value: Set<InboxPill>) {
        dataStore.edit { it[KEY_INBOX_HIDDEN_PILLS] = value.toStoredNames() }
    }

    override val inboxPillNames: Flow<Map<InboxPill, String>> =
        dataStore.data.map { PillAppearance.decodeLabels(it[KEY_INBOX_PILL_NAMES]) }

    override suspend fun setInboxPillNames(value: Map<InboxPill, String>) {
        dataStore.edit { it[KEY_INBOX_PILL_NAMES] = PillAppearance.encodeLabels(value) }
    }

    override val inboxPillIcons: Flow<Map<InboxPill, PillIcon>> =
        dataStore.data.map { PillAppearance.decodeIcons(it[KEY_INBOX_PILL_ICONS]) }

    override suspend fun setInboxPillIcons(value: Map<InboxPill, PillIcon>) {
        dataStore.edit { it[KEY_INBOX_PILL_ICONS] = PillAppearance.encodeIcons(value) }
    }

    override val swipeBetweenCategories: Flow<Boolean> =
        dataStore.data.map { it[KEY_SWIPE_BETWEEN_CATEGORIES] ?: true }

    override suspend fun setSwipeBetweenCategories(value: Boolean) {
        dataStore.edit { it[KEY_SWIPE_BETWEEN_CATEGORIES] = value }
    }

    override val inboxTabsAtBottom: Flow<Boolean> =
        dataStore.data.map { it[KEY_INBOX_TABS_AT_BOTTOM] ?: false }

    override suspend fun setInboxTabsAtBottom(value: Boolean) {
        dataStore.edit { it[KEY_INBOX_TABS_AT_BOTTOM] = value }
    }

    override val inboxUnreadToggle: Flow<Boolean> =
        dataStore.data.map { it[KEY_INBOX_UNREAD_TOGGLE] ?: true }

    override suspend fun setInboxUnreadToggle(value: Boolean) {
        dataStore.edit { it[KEY_INBOX_UNREAD_TOGGLE] = value }
    }

    // endregion

    // region Finance
    override val financePillOrder: Flow<List<FinanceTab>> =
        dataStore.data.map { it[KEY_FINANCE_PILL_ORDER].toEnumOrder() }

    override suspend fun setFinancePillOrder(value: List<FinanceTab>) {
        dataStore.edit { it[KEY_FINANCE_PILL_ORDER] = value.toStoredOrder() }
    }

    override val financeHiddenPills: Flow<Set<FinanceTab>> =
        dataStore.data.map { it[KEY_FINANCE_HIDDEN_PILLS].toHiddenPills() }

    override suspend fun setFinanceHiddenPills(value: Set<FinanceTab>) {
        dataStore.edit { it[KEY_FINANCE_HIDDEN_PILLS] = value.toStoredNames() }
    }

    // endregion

    // region Messages
    override val blockedKeywords: Flow<Set<String>> =
        dataStore.data.map { it[KEY_BLOCKED_KEYWORDS] ?: emptySet() }

    override suspend fun setBlockedKeywords(value: Set<String>) {
        dataStore.edit { it[KEY_BLOCKED_KEYWORDS] = value }
    }

    override val blockedSenders: Flow<Set<String>> =
        dataStore.data.map { it[KEY_BLOCKED_SENDERS] ?: emptySet() }

    override suspend fun setBlockedSenders(value: Set<String>) {
        dataStore.edit { it[KEY_BLOCKED_SENDERS] = value }
    }

    override val mutedSenders: Flow<Set<String>> =
        dataStore.data.map { it[KEY_MUTED_SENDERS] ?: emptySet() }

    override suspend fun setMutedSenders(value: Set<String>) {
        dataStore.edit { it[KEY_MUTED_SENDERS] = value }
    }

    // endregion

    // region Alerts
    override val alertsPillOrder: Flow<List<AlertFilter>> =
        dataStore.data.map { it[KEY_ALERTS_PILL_ORDER].toEnumOrder() }

    override suspend fun setAlertsPillOrder(value: List<AlertFilter>) {
        dataStore.edit { it[KEY_ALERTS_PILL_ORDER] = value.toStoredOrder() }
    }

    override val alertsHiddenPills: Flow<Set<AlertFilter>> =
        dataStore.data.map { it[KEY_ALERTS_HIDDEN_PILLS].toHiddenPills() }

    override suspend fun setAlertsHiddenPills(value: Set<AlertFilter>) {
        dataStore.edit { it[KEY_ALERTS_HIDDEN_PILLS] = value.toStoredNames() }
    }

    // endregion

    // region Messages
    override val messageSelectionActionOrder: Flow<List<MessageSelectionAction>> =
        dataStore.data.map { it[KEY_MESSAGE_SELECTION_ACTION_ORDER].toEnumOrder() }

    override suspend fun setMessageSelectionActionOrder(value: List<MessageSelectionAction>) {
        dataStore.edit { it[KEY_MESSAGE_SELECTION_ACTION_ORDER] = value.toStoredOrder() }
    }

    override val lastSortedVersionCode: Flow<Int> =
        dataStore.data.map { it[KEY_LAST_SORTED_VERSION_CODE] ?: 0 }

    override suspend fun setLastSortedVersionCode(value: Int) {
        dataStore.edit { it[KEY_LAST_SORTED_VERSION_CODE] = value }
    }

    // endregion

    // region Backup
    override val backupKeep: Flow<BackupKeep> =
        dataStore.data.map { it[KEY_BACKUP_KEEP].toEnum(BackupKeep.DEFAULT) }

    override suspend fun setBackupKeep(value: BackupKeep) {
        dataStore.edit { it[KEY_BACKUP_KEEP] = value.name }
    }

    override val backupIncludeAttachments: Flow<Boolean> =
        dataStore.data.map { it[KEY_BACKUP_INCLUDE_ATTACHMENTS] ?: true }

    override suspend fun setBackupIncludeAttachments(value: Boolean) {
        dataStore.edit { it[KEY_BACKUP_INCLUDE_ATTACHMENTS] = value }
    }

    override val backupIncludeBin: Flow<Boolean> =
        dataStore.data.map { it[KEY_BACKUP_INCLUDE_BIN] ?: true }

    override suspend fun setBackupIncludeBin(value: Boolean) {
        dataStore.edit { it[KEY_BACKUP_INCLUDE_BIN] = value }
    }
    // endregion

    // region Persian
    // endregion

    // region Codes
    // endregion

    private inline fun <reified T : Enum<T>> String?.toEnum(default: T): T =
        this?.let { name ->
            enumValues<T>().firstOrNull { it.name == name }
        } ?: default

    /**
     * Decodes a delimited list of enum names into a complete pill order:
     * unknown names are dropped, duplicates collapse to the first mention,
     * and every enum entry missing from the stored value is appended in
     * declaration order - a future pill can therefore never be hidden by a
     * stale stored order. Null (nothing stored) yields declaration order.
     */
    private inline fun <reified T : Enum<T>> String?.toEnumOrder(): List<T> {
        val stored =
            this
                ?.split(ORDER_DELIMITER)
                ?.mapNotNull { name -> enumValues<T>().firstOrNull { it.name == name } }
                ?.distinct()
                .orEmpty()
        return stored + enumValues<T>().filter { it !in stored }
    }

    private fun List<Enum<*>>.toStoredOrder(): String = joinToString(ORDER_DELIMITER) { it.name }

    /**
     * Decodes a stored set of enum names into the HIDDEN pills of a screen -
     * the one reader the Inbox, Finance and Alerts hidden sets share.
     * Lenient like the pill order: a name no current pill carries (removed
     * in a later version, or corrupt) is simply dropped, never a crash.
     * Null (nothing stored) means nothing hidden.
     */
    private inline fun <reified T : Enum<T>> Set<String>?.toHiddenPills(): Set<T> =
        orEmpty()
            .mapNotNull { name -> enumValues<T>().firstOrNull { it.name == name } }
            .toSet()

    private fun Set<Enum<*>>.toStoredNames(): Set<String> = map { it.name }.toSet()

    private companion object {
        // region Appearance
        val KEY_THEME = stringPreferencesKey("theme")
        // endregion

        // region Otp

        /** Legacy boolean, read for migration only; see [codeArrivalMode]. */
        val KEY_OTP_AUTO_COPY = booleanPreferencesKey("otp_auto_copy")
        val KEY_CODE_ARRIVAL_MODE = stringPreferencesKey("code_arrival_mode")
        val KEY_CATEGORY_BEHAVIOURS = stringPreferencesKey("category_behaviours")
        val KEY_NEVER_CODES_FROM_CONTACTS = booleanPreferencesKey("never_codes_from_contacts")
        val KEY_MARK_CODE_MESSAGES_READ = booleanPreferencesKey("mark_code_messages_read")
        val KEY_OTP_AUTO_DELETE = stringPreferencesKey("otp_auto_delete_policy")
        val KEY_OTP_DISPLAY_SIZE = stringPreferencesKey("otp_display_size")
        // endregion

        // region Messages
        val KEY_SHOW_TRANSACTION_DETAILS = booleanPreferencesKey("show_transaction_details")
        val KEY_MESSAGE_SORT_ORDER = stringPreferencesKey("message_sort_order")
        val KEY_RECYCLE_BIN_ENABLED = booleanPreferencesKey("recycle_bin_enabled")
        val KEY_BIN_RETENTION = stringPreferencesKey("bin_retention")
        val KEY_KEEP_PROVIDER_MESSAGES = booleanPreferencesKey("keep_provider_messages")
        val KEY_DELAYED_SEND_ENABLED = booleanPreferencesKey("delayed_send_enabled")
        val KEY_DELAYED_SEND_DELAY = stringPreferencesKey("delayed_send_delay")
        val KEY_MMS_SENDING_ENABLED = booleanPreferencesKey("mms_sending_enabled")
        // endregion

        // region Finance
        val KEY_SHOW_BALANCE = booleanPreferencesKey("show_balance")
        // endregion

        // region Signature
        val KEY_SIGNATURE = stringPreferencesKey("signature")
        // endregion

        val KEY_ONBOARDING_COMPLETE = booleanPreferencesKey("onboarding_complete")

        // region Appearance
        val KEY_SHOW_RICH_AVATARS = booleanPreferencesKey("show_rich_avatars")
        // endregion

        // region Notifications
        val KEY_NOTIFICATION_ACTIONS = stringSetPreferencesKey("notification_actions")
        // endregion

        // region Inbox
        val KEY_SWIPE_ACTIONS_ENABLED = booleanPreferencesKey("swipe_actions_enabled")
        val KEY_SWIPE_ACTION_START = stringPreferencesKey("swipe_action_start")
        val KEY_SWIPE_ACTION_END = stringPreferencesKey("swipe_action_end")
        val KEY_SWIPE_DEAD_ZONE = stringPreferencesKey("swipe_dead_zone")
        // endregion

        // region Startup
        val KEY_DEFAULT_DESTINATION = stringPreferencesKey("default_destination")
        // endregion

        // region Inbox
        val KEY_INBOX_SECTION_ENABLED = booleanPreferencesKey("inbox_section_enabled")
        // endregion

        // region Finance
        val KEY_FINANCE_SECTION_ENABLED = booleanPreferencesKey("finance_section_enabled")
        // endregion

        // region Alerts
        val KEY_ALERTS_SECTION_ENABLED = booleanPreferencesKey("alerts_section_enabled")
        // endregion

        // region Inbox
        val KEY_DEFAULT_INBOX_FILTER = stringPreferencesKey("default_inbox_filter")
        // endregion

        // region Finance
        val KEY_DEFAULT_FINANCE_FILTER = stringPreferencesKey("default_finance_filter")
        val KEY_FINANCE_CURRENCY = stringPreferencesKey("finance_currency")
        val KEY_FINANCE_DISPLAY_UNIT = stringPreferencesKey("finance_display_unit")

        // endregion

        /** Stored value of [KEY_FINANCE_CURRENCY] meaning "detect automatically". */
        const val AUTO_CURRENCY = "AUTO"

        // region Notifications
        val KEY_TRANSACTION_NOTIFICATIONS = booleanPreferencesKey("transaction_notifications")
        // endregion

        // region Messages
        val KEY_CONVERSATION_SHORTCUTS = booleanPreferencesKey("conversation_shortcuts")
        val KEY_DIRECT_CALL = booleanPreferencesKey("direct_call")
        // endregion

        // region Appearance
        val KEY_LOGO_BACKGROUND = stringPreferencesKey("logo_background")
        val KEY_MESSAGE_TEXT_SIZE = stringPreferencesKey("message_text_size")
        val KEY_VIEW_DENSITY = stringPreferencesKey("view_density")
        val KEY_VIEW_PREVIEW_LINES = stringPreferencesKey("view_preview_lines")
        val KEY_VIEW_AVATARS = booleanPreferencesKey("view_show_avatars")
        val KEY_VIEW_CATEGORY_TAG = booleanPreferencesKey("view_show_category_tag")
        val KEY_VIEW_HIGHLIGHT = booleanPreferencesKey("view_highlight")
        val KEY_VIEW_TIME_STYLE = stringPreferencesKey("view_time_style")
        val KEY_TIME_FORMAT = stringPreferencesKey("time_format")
        val KEY_CALENDAR_SYSTEM = stringPreferencesKey("calendar_system")
        val KEY_DATE_TAP_SWITCHES_CALENDAR = booleanPreferencesKey("date_tap_switches_calendar")
        val KEY_SHAMSI_MONTH_NAMES = stringPreferencesKey("shamsi_month_names")
        val KEY_SHAMSI_DIGITS = stringPreferencesKey("shamsi_digits")
        // endregion

        // region Otp
        val KEY_HANDLED_OTP_MESSAGE_ID = longPreferencesKey("handled_otp_message_id")
        val KEY_OTP_AUTO_DELETE_LAST_CUTOFF = longPreferencesKey("otp_auto_delete_last_cutoff")
        // endregion

        val KEY_SCHEDULE_SEND_TIP_SHOWN = booleanPreferencesKey("schedule_send_tip_shown")

        // region Inbox
        val KEY_INBOX_PILL_ORDER = stringPreferencesKey("inbox_pill_order")
        val KEY_INBOX_HIDDEN_PILLS = stringSetPreferencesKey("inbox_hidden_pills")
        val KEY_INBOX_PILL_NAMES = stringPreferencesKey("inbox_pill_names")
        val KEY_INBOX_PILL_ICONS = stringPreferencesKey("inbox_pill_icons")
        val KEY_SWIPE_BETWEEN_CATEGORIES = booleanPreferencesKey("swipe_between_categories")
        val KEY_INBOX_TABS_AT_BOTTOM = booleanPreferencesKey("inbox_tabs_at_bottom")
        val KEY_INBOX_UNREAD_TOGGLE = booleanPreferencesKey("inbox_unread_toggle")
        // endregion

        // region Finance
        val KEY_FINANCE_PILL_ORDER = stringPreferencesKey("finance_pill_order")
        val KEY_FINANCE_HIDDEN_PILLS = stringSetPreferencesKey("finance_hidden_pills")
        // endregion

        // region Alerts
        val KEY_ALERTS_PILL_ORDER = stringPreferencesKey("alerts_pill_order")
        val KEY_ALERTS_HIDDEN_PILLS = stringSetPreferencesKey("alerts_hidden_pills")
        // endregion

        // region Messages
        val KEY_MESSAGE_SELECTION_ACTION_ORDER = stringPreferencesKey("message_selection_action_order")
        val KEY_BLOCKED_KEYWORDS = stringSetPreferencesKey("blocked_keywords")
        val KEY_BLOCKED_SENDERS = stringSetPreferencesKey("blocked_senders")
        val KEY_MUTED_SENDERS = stringSetPreferencesKey("muted_senders")
        val KEY_LAST_SORTED_VERSION_CODE = intPreferencesKey("last_sorted_version_code")

        // endregion

        /** Separator for the stored pill-order enum name lists. */
        const val ORDER_DELIMITER = ","

        /** Sentinel stored when the default inbox filter is All (null). */
        const val FILTER_ALL = "ALL"

        // region Notifications

        /**
         * Default trio: Mark read + Reply + Delete - exactly fills the
         * platform's 3-action cap with the three most common triage moves
         * (acknowledge, respond, discard). Share exists as an option but is
         * OFF by default: forwarding message text is a deliberate opt-in.
         */
        val DEFAULT_NOTIFICATION_ACTIONS =
            setOf(NotificationAction.MARK_READ, NotificationAction.REPLY, NotificationAction.DELETE)
        // endregion

        // region Backup
        val KEY_BACKUP_KEEP = stringPreferencesKey("backup_keep")
        val KEY_BACKUP_INCLUDE_ATTACHMENTS = booleanPreferencesKey("backup_include_attachments")
        val KEY_BACKUP_INCLUDE_BIN = booleanPreferencesKey("backup_include_bin")
        // endregion

        // region Persian
        // endregion

        // region Codes
        // endregion
    }
}
