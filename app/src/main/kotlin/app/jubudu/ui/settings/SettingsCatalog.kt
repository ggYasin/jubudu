package app.jubudu.ui.settings

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.automirrored.outlined.Rule
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Pin
import androidx.compose.material.icons.outlined.SettingsBackupRestore
import androidx.compose.ui.graphics.vector.ImageVector
import app.jubudu.R
import app.jubudu.domain.model.EnabledSections

/**
 * Settings sections in display order - enum declaration order IS the order
 * of the top-level Settings screen, so tests can assert the layout without
 * composing anything.
 *
 * Each section is either a SUB-SCREEN ([subScreen] true: the top-level
 * screen shows one entry that opens a screen listing the section's rows) or
 * a DIRECT entry ([subScreen] false: the section holds exactly one row and
 * that row itself sits on the top-level screen - "Default screen" opens its
 * picker there, "Manage rules" goes straight to the rules screen, "SMS
 * signature" opens its editor; a one-row sub-screen would be a pointless
 * extra tap).
 *
 * [icon] leads the section's entry on the TOP-LEVEL screen only (the rows
 * inside a sub-screen stay plain). It is catalog data, not a `when` in the
 * screen, so the top-level rows share one render path and a new section
 * cannot compile without choosing its icon. All are Material outlined
 * glyphs already shipped with the app, so no new drawable is added; they
 * are decorative beside the row's label and rendered without a content
 * description (see SettingsScreen), so a screen reader announces the row
 * once. Finance reuses the bottom bar's wallet so the two surfaces agree.
 */
enum class SettingsSection(
    @StringRes val titleRes: Int,
    val icon: ImageVector,
    val subScreen: Boolean = true,
) {
    MESSAGES(R.string.settings_section_messages, Icons.AutoMirrored.Outlined.Chat),
    APPEARANCE(R.string.settings_section_appearance, Icons.Outlined.Palette),
    NOTIFICATIONS(R.string.settings_section_notification, Icons.Outlined.Notifications),

    // The PIN-code glyph (a dotted code box), not a push pin.
    OTP(R.string.settings_section_otp, Icons.Outlined.Pin),
    INBOX(R.string.settings_section_inbox, Icons.Outlined.Inbox),
    FINANCE(R.string.settings_section_finance, Icons.Outlined.AccountBalanceWallet),

    // Alerts are bill reminders and due dates, so a calendar - not a second
    // bell, which would read as a duplicate of Notifications.
    ALERTS(R.string.settings_section_alerts, Icons.Outlined.Event),
    STARTUP(R.string.settings_section_startup, Icons.Outlined.Home, subScreen = false),

    // The restore-arrow glyph rather than a cloud: backups land in a local
    // SAF folder, never in a cloud.
    BACKUP(R.string.settings_section_backup, Icons.Outlined.SettingsBackupRestore),
    RULES(R.string.settings_section_rules, Icons.AutoMirrored.Outlined.Rule, subScreen = false),
    SIGNATURE(R.string.settings_section_signature, Icons.Outlined.Draw, subScreen = false),

    // Ways to help the project (a GitHub star).
    SUPPORT(R.string.settings_section_support, Icons.Outlined.FavoriteBorder),
    ABOUT(R.string.settings_section_about, Icons.Outlined.Info),
    ;

    /** The rows this section hosts, in display order. */
    val items: List<SettingsItem>
        get() = SettingsItem.entries.filter { it.section == this }
}

/**
 * Every settings row in display order - the single source of truth the
 * screens render (and the search filters). [section] is never null: every
 * row lives on exactly one screen - the section's sub-screen, or the
 * top-level screen for a direct-entry section - so a row can neither be
 * orphaned nor shown twice (pinned by SettingsCatalogTest).
 */
enum class SettingsItem(
    val section: SettingsSection,
    @StringRes val titleRes: Int,
) {
    // region Messages
    ARCHIVED(SettingsSection.MESSAGES, R.string.settings_archived),
    RECYCLE_BIN(SettingsSection.MESSAGES, R.string.settings_recycle_bin),

    // Delete guard: deleting in Jubudu never deletes from the phone's own
    // SMS store (default ON). Beside the recycle bin: the two switches that
    // decide what a delete does.
    KEEP_PROVIDER_MESSAGES(SettingsSection.MESSAGES, R.string.settings_keep_provider_messages),

    // F4: how long the recycle bin keeps an entry. Placed with the other two
    // delete rows (Recycle bin, delete guard) so the section's closing
    // ACTION (Sort messages again) and its tail tests stay as they were,
    // like the delete guard before it.
    BIN_RETENTION(SettingsSection.MESSAGES, R.string.settings_bin_retention),
    BLOCK_LIST(SettingsSection.MESSAGES, R.string.settings_block_list),

    // Muted senders: the quiet middle between normal delivery and blocking
    // (messages arrive, nothing notifies). Directly under the block list it
    // is the gentler sibling of.
    MUTED_SENDERS(SettingsSection.MESSAGES, R.string.settings_muted_senders),

    // Launcher shortcuts (GitHub #81): whether pinned and recent
    // conversations appear under a long-press of the app icon. Right after
    // the block and mute lists because those two decide what this surface
    // may ever show - a blocked or muted sender is never a shortcut.
    CONVERSATION_SHORTCUTS(SettingsSection.MESSAGES, R.string.settings_conversation_shortcuts),
    STRIP_ACCENTS(SettingsSection.MESSAGES, R.string.settings_strip_accents),

    // Delayed sending (GitHub #40): the toggle, then the delay it gates -
    // both beside STRIP_ACCENTS with the other send-behaviour rows. The
    // delay row is only rendered while the toggle is on (visibleSettingsItems).
    MMS_SENDING(SettingsSection.MESSAGES, R.string.settings_mms_sending),
    DELAYED_SEND(SettingsSection.MESSAGES, R.string.settings_delayed_send),
    DELAYED_SEND_DELAY(SettingsSection.MESSAGES, R.string.settings_delayed_send_delay),
    SHOW_EXTRACTED_DETAILS(SettingsSection.MESSAGES, R.string.settings_show_transaction_details),

    // Sort by sent vs received time (GitHub #45): a radio row like the
    // other ordering choices; defaults to received so nothing reshuffles.
    MESSAGE_SORT_ORDER(SettingsSection.MESSAGES, R.string.settings_message_sort_order),

    // Order of the conversation selection-bar actions (GitHub #61): which
    // of Copy / Delete / More details / Forward / ... sit inline. In
    // Messages with the other conversation-view rows (extracted details,
    // sort order), right after them: it is about reading messages, not
    // about the Inbox list. Order only - no hiding, every action stays
    // reachable (ConversationSelectionBarLayout).
    SELECTION_ACTION_ORDER(SettingsSection.MESSAGES, R.string.settings_selection_action_order),

    // Direct call (GitHub #99 follow-up): whether the Call button - the
    // conversation title bar's AND the notification's Call action - places
    // the call at once or opens the dialer prefilled (default). ONE row for
    // ONE preference: the notification-action picker surfaces the same
    // switch as a nested control under its Call entry, writing this same
    // preference, because the catalog contract (SettingsCatalogTest) is
    // that every row lives on exactly one screen. It sits in Messages as the
    // last PREFERENCE, right after the message-action order: both are "what
    // the buttons in a conversation do", and the Call button is a
    // conversation control first (the notification action is its mirror),
    // whereas Notifications holds what a notification SHOWS, not what a tap
    // does.
    DIRECT_CALL(SettingsSection.MESSAGES, R.string.settings_direct_call),

    // Sort messages again: re-runs categorisation and extraction over every
    // stored message. It lived in Inbox, but it re-reads MESSAGES - the
    // Finance and Alerts tabs change with it as much as the Inbox does, and
    // the Finance currency override points at it - so Messages is the honest
    // home. Last in the block, after every preference: a one-shot maintenance
    // ACTION (like Clear older OTPs closes the OTP block), not a setting you
    // tune, and the only Messages row with a confirmation dialog and a
    // progress banner.
    SORT_AGAIN(SettingsSection.MESSAGES, R.string.settings_sort_again),
    // endregion

    // region Appearance
    THEME(SettingsSection.APPEARANCE, R.string.settings_theme),
    DYNAMIC_COLOR(SettingsSection.APPEARANCE, R.string.settings_dynamic_color),
    SHOW_RICH_AVATARS(SettingsSection.APPEARANCE, R.string.settings_show_rich_avatars),
    LOGO_BACKGROUND(SettingsSection.APPEARANCE, R.string.settings_logo_background),

    // Appearance (GitHub #157): in-app multiplier for bubble text, on top of
    // Android's own font-size setting (every sp size already honours that).
    MESSAGE_TEXT_SIZE(SettingsSection.APPEARANCE, R.string.settings_message_text_size),

    // Appearance (F21): list density, preview lines, avatars, tags, bold amounts and codes.
    VIEW_OPTIONS(SettingsSection.APPEARANCE, R.string.settings_view_options),

    // Appearance (GitHub #158): 12/24-hour clock for every time the app
    // writes; the default follows the phone.
    TIME_FORMAT(SettingsSection.APPEARANCE, R.string.settings_time_format),

    // Appearance (F13): Shamsi dates. The last three rows only act while the calendar is Shamsi
    // (tap switch excepted: it stays usable so the user can flip back).
    CALENDAR_SYSTEM(SettingsSection.APPEARANCE, R.string.settings_calendar_system),
    DATE_TAP_SWITCHES_CALENDAR(SettingsSection.APPEARANCE, R.string.settings_date_tap_switches_calendar),
    SHAMSI_MONTH_NAMES(SettingsSection.APPEARANCE, R.string.settings_shamsi_month_names),
    SHAMSI_DIGITS(SettingsSection.APPEARANCE, R.string.settings_shamsi_digits),
    // endregion

    // region Notifications
    DELIVERY_REPORTS(SettingsSection.NOTIFICATIONS, R.string.settings_delivery_reports),
    NOTIFICATION_ACTIONS(SettingsSection.NOTIFICATIONS, R.string.settings_notification_actions),
    CATEGORY_BEHAVIOUR(SettingsSection.NOTIFICATIONS, R.string.settings_category_behaviour),
    TRANSACTION_NOTIFICATIONS(SettingsSection.NOTIFICATIONS, R.string.settings_transaction_notifications),

    // Escape hatch to Android's own notification settings for this app -
    // the only place per-channel sound/vibration/importance can be tuned.
    // An ACTION row, not a preference: nothing is stored or backed up.
    SYSTEM_NOTIFICATION_SETTINGS(SettingsSection.NOTIFICATIONS, R.string.settings_system_notifications),
    // endregion

    // region Otp
    OTP_CODE_ARRIVAL(SettingsSection.OTP, R.string.settings_code_arrival),
    OTP_POPUP_PERMISSION(SettingsSection.OTP, R.string.settings_code_popup_permission),
    OTP_AUTO_DELETE(SettingsSection.OTP, R.string.settings_otp_auto_delete),
    OTP_SIZE(SettingsSection.OTP, R.string.settings_otp_size),
    CLEAR_OTP(SettingsSection.OTP, R.string.settings_clear_otp),
    OTP_NEVER_FROM_CONTACTS(SettingsSection.OTP, R.string.settings_code_never_contacts),
    OTP_MARK_READ(SettingsSection.OTP, R.string.settings_code_mark_read),
    // endregion

    // region Inbox
    SHOW_INBOX_TAB(SettingsSection.INBOX, R.string.settings_show_inbox_tab),
    INBOX_PILL_ORDER(SettingsSection.INBOX, R.string.settings_pill_order),

    // Pill customisation (issue #49), grouped right under the order they
    // refine: which pills show, and the Unread switch.
    INBOX_VISIBLE_PILLS(SettingsSection.INBOX, R.string.settings_inbox_visible_pills),
    INBOX_CATEGORIES(SettingsSection.INBOX, R.string.settings_edit_categories),
    INBOX_UNREAD_TOGGLE(SettingsSection.INBOX, R.string.settings_inbox_unread_toggle),
    DEFAULT_INBOX_FILTER(SettingsSection.INBOX, R.string.settings_default_inbox_filter),
    SWIPE_ACTIONS_ENABLED(SettingsSection.INBOX, R.string.settings_swipe_actions_enabled),
    SWIPE_RIGHT(SettingsSection.INBOX, R.string.settings_swipe_right),
    SWIPE_LEFT(SettingsSection.INBOX, R.string.settings_swipe_left),
    SWIPE_DEAD_ZONE(SettingsSection.INBOX, R.string.settings_swipe_dead_zone),
    SWIPE_BETWEEN_CATEGORIES(SettingsSection.INBOX, R.string.settings_swipe_between_categories),
    // endregion

    // region Finance
    SHOW_FINANCE_TAB(SettingsSection.FINANCE, R.string.settings_show_finance_tab),
    FINANCE_PILL_ORDER(SettingsSection.FINANCE, R.string.settings_pill_order),

    // Same pill visibility the Inbox has, right under the order it refines.
    FINANCE_VISIBLE_PILLS(SettingsSection.FINANCE, R.string.settings_inbox_visible_pills),
    SHOW_BALANCE(SettingsSection.FINANCE, R.string.settings_show_balance),
    DEFAULT_FINANCE_FILTER(SettingsSection.FINANCE, R.string.settings_default_finance_filter),

    // Currency override (issue #65): the safety net when detection from the
    // message / SIM is unreliable. Sits last in Finance - a rarely-touched
    // correction, not a daily control.
    FINANCE_CURRENCY(SettingsSection.FINANCE, R.string.settings_finance_currency),
    FINANCE_DISPLAY_UNIT(SettingsSection.FINANCE, R.string.settings_finance_display_unit),
    // endregion

    // region Alerts
    SHOW_ALERTS_TAB(SettingsSection.ALERTS, R.string.settings_show_alerts_tab),
    ALERTS_PILL_ORDER(SettingsSection.ALERTS, R.string.settings_pill_order),
    ALERTS_VISIBLE_PILLS(SettingsSection.ALERTS, R.string.settings_inbox_visible_pills),
    // endregion

    // region Startup
    DEFAULT_SCREEN(SettingsSection.STARTUP, R.string.settings_default_screen),
    // endregion

    // region Backup
    BACKUP_NOW(SettingsSection.BACKUP, R.string.settings_backup_now),
    RESTORE(SettingsSection.BACKUP, R.string.settings_restore),
    BACKUP_SETTINGS(SettingsSection.BACKUP, R.string.settings_backup_settings),
    RESTORE_SETTINGS(SettingsSection.BACKUP, R.string.settings_restore_settings),
    BACKUP_FREQUENCY(SettingsSection.BACKUP, R.string.settings_backup_frequency),
    BACKUP_LOCATION(SettingsSection.BACKUP, R.string.settings_backup_location),
    BACKUP_KEEP(SettingsSection.BACKUP, R.string.settings_backup_keep),
    BACKUP_INCLUDE_ATTACHMENTS(SettingsSection.BACKUP, R.string.settings_backup_include_attachments),
    BACKUP_INCLUDE_BIN(SettingsSection.BACKUP, R.string.settings_backup_include_bin),
    BACKUP_STATUS(SettingsSection.BACKUP, R.string.settings_backup_status),
    // endregion

    // region Rules
    MANAGE_RULES(SettingsSection.RULES, R.string.settings_manage_rules),
    // endregion

    // region Signature
    SIGNATURE(SettingsSection.SIGNATURE, R.string.settings_signature),

    // endregion

    // region Support
    // The no-cost way to help: opens the repository (the same URL as About's
    // Source code row) so the user can star it.
    STAR_ON_GITHUB(SettingsSection.SUPPORT, R.string.settings_star_on_github),
    // endregion

    // region About
    VERSION(SettingsSection.ABOUT, R.string.settings_version),
    SOURCE_CODE(SettingsSection.ABOUT, R.string.settings_source_code),

    // In-app diagnostic log report (preview + share); an action row that
    // opens its own screen, nothing stored, nothing to back up.
    SHARE_LOGS(SettingsSection.ABOUT, R.string.settings_share_logs),

    // Formerly trailing standalone rows; they are about the app, so they
    // live on the About sub-screen below Version and Source code.
    PERMISSIONS(SettingsSection.ABOUT, R.string.settings_permissions),
    PRIVACY_POLICY(SettingsSection.ABOUT, R.string.settings_privacy_policy),
    LICENSES(SettingsSection.ABOUT, R.string.settings_licenses),
    // endregion

    // Only for items of a NEW section declared last: items of an EXISTING section go at the end
    // of that section's run above (declaration order is row order; SettingsCatalogTest enforces it).
    // region Persian
    // endregion

    // region Codes
    // endregion

    ;

    /**
     * Whether this row is reached through a sub-screen (true) or sits on
     * the top-level Settings screen itself (false) - the fact a deep link
     * or search hit needs to pick its navigation target.
     */
    val nested: Boolean
        get() = section.subScreen
}

/**
 * What the settings screens have to render with, beyond the catalog itself:
 * the two kinds of conditional visibility. Both follow the same pattern -
 * a toggle row stays, the rows it gates disappear while it is off.
 */
data class SettingsVisibility(
    val sections: EnabledSections,
    /** "Delay before sending" - gates the "Sending delay" picker. */
    val delayedSendEnabled: Boolean,
    /** "When a code arrives" is Popup - gates the overlay permission row. */
    val popupSelected: Boolean = true,
) {
    fun showsOther(item: SettingsItem): Boolean =
        when (item) {
            SettingsItem.DELAYED_SEND_DELAY -> delayedSendEnabled
            SettingsItem.OTP_POPUP_PERMISSION -> popupSelected
            else -> true
        }
}

/**
 * The rows the settings screens render given the current toggles.
 *
 * A disabled Inbox/Finance/Alerts section keeps ONLY its "Show … tab"
 * toggle - the remaining rows configure a screen that no longer exists, so
 * showing them would be noise (and the toggle staying visible is what lets
 * the user re-enable the section). The section's sub-screen therefore stays
 * listed and reachable, showing just that toggle: hiding the sub-screen
 * would strand a user who disabled the section from inside it.
 *
 * "Sending delay" is meaningless while "Delay before sending" is off, so it
 * is hidden the same way. Every other row is untouched.
 */
fun visibleSettingsItems(visibility: SettingsVisibility): List<SettingsItem> =
    SettingsItem.entries.filter { item ->
        when (item.section) {
            SettingsSection.INBOX -> visibility.sections.inbox || item == SettingsItem.SHOW_INBOX_TAB
            SettingsSection.FINANCE -> visibility.sections.finance || item == SettingsItem.SHOW_FINANCE_TAB
            SettingsSection.ALERTS -> visibility.sections.alerts || item == SettingsItem.SHOW_ALERTS_TAB
            else -> visibility.showsOther(item)
        }
    }

/**
 * One entry of the top-level Settings screen, in display order: a section
 * that opens a sub-screen, or the single row of a direct-entry section
 * rendered in place. Derived from [SettingsSection] order, so the top-level
 * layout is a pure function of the catalog.
 */
sealed interface SettingsTopLevelEntry {
    val section: SettingsSection

    /** The decorative leading icon of this entry - the section's, by construction. */
    val icon: ImageVector
        get() = section.icon

    /** Opens the section's sub-screen. */
    data class SubScreen(
        override val section: SettingsSection,
    ) : SettingsTopLevelEntry

    /** The section's one row, rendered on the top-level screen itself. */
    data class Direct(
        override val section: SettingsSection,
        val item: SettingsItem,
    ) : SettingsTopLevelEntry
}

/** The top-level Settings screen's entries, in the order they are shown. */
fun settingsTopLevelEntries(): List<SettingsTopLevelEntry> =
    SettingsSection.entries.map { section ->
        if (section.subScreen) {
            SettingsTopLevelEntry.SubScreen(section)
        } else {
            SettingsTopLevelEntry.Direct(section, section.items.single())
        }
    }
