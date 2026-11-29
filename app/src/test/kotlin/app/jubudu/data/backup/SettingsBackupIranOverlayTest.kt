package app.jubudu.data.backup

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import app.jubudu.data.db.RuleEntity
import app.jubudu.data.rules.RuleImporter
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/** The `iranOverlay` section of the settings-and-rules backup (rules-port-spec 5.3). Synthetic data only. */
class SettingsBackupIranOverlayTest {
    @get:Rule
    val tmp = TemporaryFolder()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val json = Json { ignoreUnknownKeys = true }

    @After
    fun tearDown() {
        scope.cancel()
    }

    private class NoRules : UserRuleStore {
        override suspend fun userRules(): List<RuleEntity> = emptyList()

        override suspend fun upsertUserRules(rules: List<RuleEntity>) = Unit
    }

    private class FakeOverlay(
        var content: IranOverlayBackup = IranOverlayBackup(),
    ) : IranOverlayBackupStore {
        override suspend fun export() = content

        override suspend fun restore(backup: IranOverlayBackup): IranOverlayRestore {
            content = IranOverlayBackup(content.rows + backup.rows, content.switches + backup.switches)
            return IranOverlayRestore(backup.rows.size + backup.switches.size, 0)
        }
    }

    private fun manager(
        name: String,
        overlay: IranOverlayBackupStore?,
    ): SettingsBackupManager {
        val ds: DataStore<Preferences> = PreferenceDataStoreFactory.create(scope = scope) { tmp.newFile("$name.preferences_pb") }
        return SettingsBackupManager(ds, json, "test", NoRules(), RuleImporter(json), iranOverlay = overlay)
    }

    @Test
    fun overlayRoundTripsThroughTheBackupFile() =
        runBlocking {
            val source =
                FakeOverlay(
                    IranOverlayBackup(
                        listOf(IranOverlayBackup.Row("marketing", "add:1234abcd", "my phrase", "ADD", 5L, "SPAM")),
                        listOf(IranOverlayBackup.Switch("political", false, "PROMO")),
                    ),
                )
            val out = ByteArrayOutputStream()
            manager("a", source).exportTo(out)
            assertThat(json.decodeFromString(JsonObject.serializer(), out.toString(Charsets.UTF_8)).containsKey("iranOverlay")).isTrue()
            val target = FakeOverlay()
            val result = manager("b", target).importFrom(ByteArrayInputStream(out.toByteArray()))
            assertThat(result.iranOverlay).isEqualTo(2)
            assertThat(target.content).isEqualTo(source.content)
        }

    @Test
    fun fileWithoutTheSectionAndManagerWithoutAStoreStillWork() =
        runBlocking {
            val out = ByteArrayOutputStream()
            manager("c", null).exportTo(out)
            assertThat(out.toString(Charsets.UTF_8)).doesNotContain("iranOverlay")
            val target = FakeOverlay()
            assertThat(manager("d", target).importFrom(ByteArrayInputStream(out.toByteArray())).iranOverlay).isEqualTo(0)
            assertThat(target.content).isEqualTo(IranOverlayBackup())
        }

    @Test
    fun badRowsAreSkippedAndCountedNotFatal() =
        runBlocking {
            val text =
                """{"type":"jubudu-settings","formatVersion":2,"settings":{},"iranOverlay":{"rows":[{"family":"a","phraseId":"b","text":"c","action":"ADD"},{"bad":1}],"switches":"nope"}}"""
            val target = FakeOverlay()
            val result = manager("e", target).importFrom(ByteArrayInputStream(text.toByteArray()))
            assertThat(result.iranOverlay).isEqualTo(1)
            assertThat(result.skipped).isEqualTo(2)
            assertThat(target.content.rows).hasSize(1)
        }

    @Test
    fun aSectionThatIsNotAnObjectRejectsTheWholeRestore() {
        val text = """{"type":"jubudu-settings","formatVersion":2,"settings":{},"iranOverlay":[1,2]}"""
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { manager("f", FakeOverlay()).importFrom(ByteArrayInputStream(text.toByteArray())) }
        }
    }
}
