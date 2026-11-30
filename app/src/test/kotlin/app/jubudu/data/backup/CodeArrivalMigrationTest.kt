package app.jubudu.data.backup

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import app.jubudu.data.prefs.SettingsRepositoryImpl
import app.jubudu.data.rules.RuleImporter
import app.jubudu.domain.model.CodeArrivalMode
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream

/** The old boolean auto-copy setting migrates into "When a code arrives", from disk and from old backups. */
class CodeArrivalMigrationTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val json = Json { ignoreUnknownKeys = true }
    private val legacyKey = booleanPreferencesKey("otp_auto_copy")
    private val modeKey = stringPreferencesKey("code_arrival_mode")

    @After
    fun tearDown() = scope.cancel()

    private fun store(name: String): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(scope = scope) { tmp.newFile("$name.preferences_pb") }

    private suspend fun restore(
        store: DataStore<Preferences>,
        settings: String,
    ) = SettingsBackupManager(store, json, appVersion = "t", userRules = NoRules, ruleImporter = RuleImporter(json))
        .importFrom(ByteArrayInputStream("""{"type":"jubudu-settings","formatVersion":1,"settings":{$settings}}""".toByteArray()))

    private object NoRules : UserRuleStore {
        override suspend fun userRules() = emptyList<app.jubudu.data.db.RuleEntity>()

        override suspend fun upsertUserRules(rules: List<app.jubudu.data.db.RuleEntity>) = Unit
    }

    @Test
    fun `defaults for a fresh install`() =
        runBlocking {
            val repo = SettingsRepositoryImpl(store("fresh"))
            assertThat(repo.codeArrivalMode.first()).isEqualTo(CodeArrivalMode.COPY_AND_NOTIFY)
            assertThat(repo.neverCodesFromContacts.first()).isTrue()
            assertThat(repo.markCodeMessagesRead.first()).isFalse()
        }

    @Test
    fun `a stored old boolean maps to a mode until a new one is chosen`() =
        runBlocking {
            val on = store("legacy-on").also { s -> s.edit { it[legacyKey] = true } }
            assertThat(SettingsRepositoryImpl(on).codeArrivalMode.first()).isEqualTo(CodeArrivalMode.COPY_AND_NOTIFY)
            val off = store("legacy-off").also { s -> s.edit { it[legacyKey] = false } }
            val repo = SettingsRepositoryImpl(off)
            assertThat(repo.codeArrivalMode.first()).isEqualTo(CodeArrivalMode.OFF)
            repo.setCodeArrivalMode(CodeArrivalMode.COPY_SILENT)
            assertThat(repo.codeArrivalMode.first()).isEqualTo(CodeArrivalMode.COPY_SILENT)
            // The old key is gone once the new one is written.
            assertThat(off.data.first().contains(legacyKey)).isFalse()
        }

    @Test
    fun `the new key wins over a leftover old key`() =
        runBlocking {
            val s = store("both")
            s.edit {
                it[legacyKey] = false
                it[modeKey] = CodeArrivalMode.POPUP.name
            }
            assertThat(SettingsRepositoryImpl(s).codeArrivalMode.first()).isEqualTo(CodeArrivalMode.POPUP)
        }

    @Test
    fun `an unknown stored mode falls back to the default`() =
        runBlocking {
            val s = store("unknown")
            s.edit { it[modeKey] = "FUTURE_MODE" }
            assertThat(SettingsRepositoryImpl(s).codeArrivalMode.first()).isEqualTo(CodeArrivalMode.DEFAULT)
        }

    @Test
    fun `an old backup with only the boolean restores as a mode and replaces the stored choice`() =
        runBlocking {
            val s = store("restore-old")
            val repo = SettingsRepositoryImpl(s)
            repo.setCodeArrivalMode(CodeArrivalMode.POPUP)
            val result = restore(s, """"otp_auto_copy":false""")
            assertThat(result.applied).isEqualTo(1)
            assertThat(result.skipped).isEqualTo(0)
            assertThat(repo.codeArrivalMode.first()).isEqualTo(CodeArrivalMode.OFF)
            val result2 = restore(s, """"otp_auto_copy":true""")
            assertThat(result2.applied).isEqualTo(1)
            assertThat(repo.codeArrivalMode.first()).isEqualTo(CodeArrivalMode.COPY_AND_NOTIFY)
        }

    @Test
    fun `a backup with both keys uses the new one and skips the old`() =
        runBlocking {
            val s = store("restore-both")
            val result = restore(s, """"otp_auto_copy":false,"code_arrival_mode":"COPY_SILENT"""")
            assertThat(result.applied).isEqualTo(1)
            assertThat(result.skipped).isEqualTo(1)
            assertThat(SettingsRepositoryImpl(s).codeArrivalMode.first()).isEqualTo(CodeArrivalMode.COPY_SILENT)
        }

    @Test
    fun `new settings round trip through a backup`() =
        runBlocking {
            val s = store("round")
            restore(s, """"never_codes_from_contacts":false,"mark_code_messages_read":true,"code_arrival_mode":"POPUP"""")
            val repo = SettingsRepositoryImpl(s)
            assertThat(repo.neverCodesFromContacts.first()).isFalse()
            assertThat(repo.markCodeMessagesRead.first()).isTrue()
            assertThat(repo.codeArrivalMode.first()).isEqualTo(CodeArrivalMode.POPUP)
        }

    @Test
    fun `a device with only the old auto-copy false exports Off and restores as Off`() =
        runBlocking {
            val source = store("export-legacy")
            source.edit { it[legacyKey] = false }
            val out = java.io.ByteArrayOutputStream()
            SettingsBackupManager(source, json, appVersion = "t", userRules = NoRules, ruleImporter = RuleImporter(json)).exportTo(out)
            val target = store("import-legacy")
            SettingsBackupManager(target, json, appVersion = "t", userRules = NoRules, ruleImporter = RuleImporter(json))
                .importFrom(ByteArrayInputStream(out.toByteArray()))
            assertThat(SettingsRepositoryImpl(target).codeArrivalMode.first()).isEqualTo(CodeArrivalMode.OFF)
        }
}
