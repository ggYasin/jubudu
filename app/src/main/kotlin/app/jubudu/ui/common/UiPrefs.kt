package app.jubudu.ui.common

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import app.jubudu.di.UiSettingsDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/** How often the local backup worker runs. */
enum class BackupFrequency {
    OFF,
    DAILY,
    WEEKLY,
}

/**
 * What the last message backup did. [error] is a [app.jubudu.data.backup.BackupFailure] name,
 * null when it succeeded; [messages] and [sizeBytes] are then the finished backup's.
 */
data class LastBackupStatus(
    val atMs: Long,
    val messages: Int,
    val sizeBytes: Long,
    val verified: Boolean,
    val error: String? = null,
    /** When and how many messages the last SUCCESSFUL backup had; kept when a later run fails or is interrupted. */
    val lastSuccessAtMs: Long? = null,
    val lastSuccessMessages: Int = 0,
    /** Attachment files that were gone or unreadable and are not in the backup. */
    val missingAttachments: Int = 0,
    /** Scheduled (unsent) messages that are not in the XML (they are only in the extras file). */
    val skippedScheduled: Int = 0,
    /** True when the old-format JSON file (restorable by this app today) was written next to the XML. */
    val legacyJsonWritten: Boolean = false,
)

/**
 * UI-owned preferences that sit outside the core settings contract:
 * dynamic color, delivery reports, accent stripping, backup frequency and
 * the disabled-rule parking lot.
 */
@Singleton
class UiPrefs
    @Inject
    constructor(
        @UiSettingsDataStore private val dataStore: DataStore<Preferences>,
    ) {
        val dynamicColor: Flow<Boolean> = dataStore.data.map { it[KEY_DYNAMIC_COLOR] ?: true }

        suspend fun setDynamicColor(value: Boolean) {
            dataStore.edit { it[KEY_DYNAMIC_COLOR] = value }
        }

        val deliveryReports: Flow<Boolean> = dataStore.data.map { it[KEY_DELIVERY_REPORTS] ?: false }

        suspend fun setDeliveryReports(value: Boolean) {
            dataStore.edit { it[KEY_DELIVERY_REPORTS] = value }
        }

        /**
         * Auto strip accents on send (GitHub #17): when ON, an outgoing SMS
         * body has its accented letters folded to plain GSM-7 twins (č->c)
         * IF AND ONLY IF that reduces the billable segment count - one
         * diacritic otherwise flips the whole message from GSM-7 (160
         * chars) to UCS-2 (70/67). Default OFF: silently rewriting what the
         * user typed is opt-in (the reporter's ask); the compose bar's
         * per-message é→e button covers everyone else. Lives beside
         * [deliveryReports] - the other send-behaviour preference - and
         * like it sits outside the settings backup by construction (this
         * DataStore is not the backed-up settings store).
         */
        val stripAccents: Flow<Boolean> = dataStore.data.map { it[KEY_STRIP_ACCENTS] ?: false }

        suspend fun setStripAccents(value: Boolean) {
            dataStore.edit { it[KEY_STRIP_ACCENTS] = value }
        }

        val backupFrequency: Flow<BackupFrequency> =
            dataStore.data.map { prefs ->
                prefs[KEY_BACKUP_FREQUENCY]?.let { name ->
                    BackupFrequency.entries.firstOrNull { it.name == name }
                } ?: BackupFrequency.OFF
            }

        suspend fun setBackupFrequency(value: BackupFrequency) {
            dataStore.edit { it[KEY_BACKUP_FREQUENCY] = value.name }
        }

        /**
         * SAF tree uri of the user-chosen automatic-backup directory (a
         * persistable-permission grant taken at pick time), null until the
         * user has picked one. DAILY/WEEKLY only activate once this is set.
         */
        val backupDirectoryUri: Flow<String?> = dataStore.data.map { it[KEY_BACKUP_DIRECTORY_URI] }

        suspend fun setBackupDirectoryUri(value: String?) {
            dataStore.edit { prefs ->
                if (value == null) prefs.remove(KEY_BACKUP_DIRECTORY_URI) else prefs[KEY_BACKUP_DIRECTORY_URI] = value
            }
        }

        /**
         * Raised by the backup worker when the chosen directory is gone or
         * its permission was revoked; surfaced as a warning in Settings (the
         * fix - re-picking the directory - lives there) and cleared on the
         * next successful run or re-pick.
         */
        val backupDirectoryError: Flow<Boolean> = dataStore.data.map { it[KEY_BACKUP_DIRECTORY_ERROR] ?: false }

        suspend fun setBackupDirectoryError(value: Boolean) {
            dataStore.edit { it[KEY_BACKUP_DIRECTORY_ERROR] = value }
        }

        /** Wall-clock time of the last successful automatic backup (WEEKLY throttle). */
        val lastAutoBackupMs: Flow<Long> = dataStore.data.map { it[KEY_LAST_AUTO_BACKUP_MS] ?: 0L }

        suspend fun setLastAutoBackupMs(value: Long) {
            dataStore.edit { it[KEY_LAST_AUTO_BACKUP_MS] = value }
        }

        /**
         * Outcome of the last message backup (manual or scheduled), shown in Settings > Backup.
         * Null until one ran. Device state: sits outside the settings backup.
         */
        val lastBackupStatus: Flow<LastBackupStatus?> =
            dataStore.data.map { prefs ->
                val at = prefs[KEY_STATUS_AT] ?: return@map null
                LastBackupStatus(
                    atMs = at,
                    messages = prefs[KEY_STATUS_MESSAGES] ?: 0,
                    sizeBytes = prefs[KEY_STATUS_SIZE] ?: 0L,
                    verified = prefs[KEY_STATUS_VERIFIED] ?: false,
                    error = prefs[KEY_STATUS_ERROR],
                    lastSuccessAtMs = prefs[KEY_STATUS_SUCCESS_AT],
                    lastSuccessMessages = prefs[KEY_STATUS_SUCCESS_MESSAGES] ?: 0,
                    missingAttachments = prefs[KEY_STATUS_MISSING] ?: 0,
                    skippedScheduled = prefs[KEY_STATUS_SCHEDULED] ?: 0,
                    legacyJsonWritten = prefs[KEY_STATUS_LEGACY] ?: false,
                )
            }

        suspend fun setLastBackupStatus(value: LastBackupStatus) {
            dataStore.edit {
                it[KEY_STATUS_AT] = value.atMs
                it[KEY_STATUS_MESSAGES] = value.messages
                it[KEY_STATUS_SIZE] = value.sizeBytes
                it[KEY_STATUS_VERIFIED] = value.verified
                if (value.error == null) it.remove(KEY_STATUS_ERROR) else it[KEY_STATUS_ERROR] = value.error
                val success = value.lastSuccessAtMs
                if (success == null) it.remove(KEY_STATUS_SUCCESS_AT) else it[KEY_STATUS_SUCCESS_AT] = success
                it[KEY_STATUS_SUCCESS_MESSAGES] = value.lastSuccessMessages
                it[KEY_STATUS_MISSING] = value.missingAttachments
                it[KEY_STATUS_SCHEDULED] = value.skippedScheduled
                it[KEY_STATUS_LEGACY] = value.legacyJsonWritten
            }
        }

        /** Runs of the scheduled backup the system stopped in a row, and when the last one was. Device state. */
        suspend fun backupInterruptStreak(): Int = dataStore.data.first()[KEY_INTERRUPT_STREAK] ?: 0

        suspend fun backupInterruptedAtMs(): Long = dataStore.data.first()[KEY_INTERRUPT_AT] ?: 0L

        suspend fun setBackupInterrupts(
            streak: Int,
            atMs: Long,
        ) {
            dataStore.edit {
                it[KEY_INTERRUPT_STREAK] = streak
                it[KEY_INTERRUPT_AT] = atMs
            }
        }

        /**
         * Rules the user disabled, stored as "source|definitionJson" entries. A
         * disabled rule is removed from the database (so the engine skips it)
         * and parked here until re-enabled.
         */
        val disabledRules: Flow<Set<String>> = dataStore.data.map { it[KEY_DISABLED_RULES] ?: emptySet() }

        suspend fun addDisabledRule(entry: String) {
            dataStore.edit { prefs ->
                prefs[KEY_DISABLED_RULES] = (prefs[KEY_DISABLED_RULES] ?: emptySet()) + entry
            }
        }

        suspend fun removeDisabledRule(entry: String) {
            dataStore.edit { prefs ->
                prefs[KEY_DISABLED_RULES] = (prefs[KEY_DISABLED_RULES] ?: emptySet()) - entry
            }
        }

        private companion object {
            val KEY_DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
            val KEY_DELIVERY_REPORTS = booleanPreferencesKey("delivery_reports")
            val KEY_STRIP_ACCENTS = booleanPreferencesKey("strip_accents")
            val KEY_BACKUP_FREQUENCY = stringPreferencesKey("backup_frequency")
            val KEY_BACKUP_DIRECTORY_URI = stringPreferencesKey("backup_directory_uri")
            val KEY_BACKUP_DIRECTORY_ERROR = booleanPreferencesKey("backup_directory_error")
            val KEY_LAST_AUTO_BACKUP_MS = longPreferencesKey("last_auto_backup_ms")
            val KEY_STATUS_AT = longPreferencesKey("backup_status_at")
            val KEY_STATUS_MESSAGES = intPreferencesKey("backup_status_messages")
            val KEY_STATUS_SIZE = longPreferencesKey("backup_status_size")
            val KEY_STATUS_VERIFIED = booleanPreferencesKey("backup_status_verified")
            val KEY_STATUS_ERROR = stringPreferencesKey("backup_status_error")
            val KEY_STATUS_SUCCESS_AT = longPreferencesKey("backup_status_success_at")
            val KEY_STATUS_SUCCESS_MESSAGES = intPreferencesKey("backup_status_success_messages")
            val KEY_STATUS_MISSING = intPreferencesKey("backup_status_missing")
            val KEY_STATUS_SCHEDULED = intPreferencesKey("backup_status_scheduled")
            val KEY_STATUS_LEGACY = booleanPreferencesKey("backup_status_legacy")
            val KEY_INTERRUPT_STREAK = intPreferencesKey("backup_interrupt_streak")
            val KEY_INTERRUPT_AT = longPreferencesKey("backup_interrupt_at")

            // "blocked_senders" once lived here as the Settings dialog's
            // mirror; the blocklist moved to SettingsRepository (backed up,
            // single authority) - SenderBlocker.reconcileLegacy drains the
            // old key on app start.
            val KEY_DISABLED_RULES = stringSetPreferencesKey("disabled_rules")
        }
    }
