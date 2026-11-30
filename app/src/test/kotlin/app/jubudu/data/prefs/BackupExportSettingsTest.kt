package app.jubudu.data.prefs

import app.jubudu.data.backup.BackupFileNames
import app.jubudu.domain.model.BackupKeep
import app.jubudu.testing.FakeSettingsRepository
import app.jubudu.testing.InMemoryPreferencesDataStore
import app.jubudu.ui.common.LastBackupStatus
import app.jubudu.ui.common.UiPrefs
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.util.concurrent.TimeUnit

/** Plumbing of the three export settings, the last-backup status and the XML file names. */
class BackupExportSettingsTest {
    @get:Rule
    val timeout: Timeout = Timeout(60, TimeUnit.SECONDS)

    @Test
    fun `defaults are keep 5, attachments on, bin on`() =
        runBlocking {
            val repo = SettingsRepositoryImpl(InMemoryPreferencesDataStore())
            assertThat(repo.backupKeep.first()).isEqualTo(BackupKeep.KEEP_5)
            assertThat(repo.backupIncludeAttachments.first()).isTrue()
            assertThat(repo.backupIncludeBin.first()).isTrue()
            val fake = FakeSettingsRepository()
            assertThat(fake.backupKeep.first()).isEqualTo(BackupKeep.KEEP_5)
            assertThat(fake.backupIncludeAttachments.first()).isTrue()
            assertThat(fake.backupIncludeBin.first()).isTrue()
        }

    @Test
    fun `values are stored and read back`() =
        runBlocking {
            val repo = SettingsRepositoryImpl(InMemoryPreferencesDataStore())
            for (keep in BackupKeep.entries) {
                repo.setBackupKeep(keep)
                assertThat(repo.backupKeep.first()).isEqualTo(keep)
            }
            repo.setBackupIncludeAttachments(false)
            repo.setBackupIncludeBin(false)
            assertThat(repo.backupIncludeAttachments.first()).isFalse()
            assertThat(repo.backupIncludeBin.first()).isFalse()
        }

    @Test
    fun `the keep options are 2, 3, 5, 10 and all`() {
        assertThat(BackupKeep.entries.map { it.count }).containsExactly(2, 3, 5, 10, null).inOrder()
    }

    @Test
    fun `last backup status round trips and an error clears`() =
        runBlocking {
            val prefs = UiPrefs(InMemoryPreferencesDataStore())
            assertThat(prefs.lastBackupStatus.first()).isNull()
            prefs.setLastBackupStatus(LastBackupStatus(1_700_000_000_000L, 42, 1234L, true, null))
            assertThat(prefs.lastBackupStatus.first()).isEqualTo(LastBackupStatus(1_700_000_000_000L, 42, 1234L, true, null))
            prefs.setLastBackupStatus(LastBackupStatus(1_700_000_100_000L, 0, 0L, false, "VERIFY_FAILED"))
            assertThat(prefs.lastBackupStatus.first()!!.error).isEqualTo("VERIFY_FAILED")
            prefs.setLastBackupStatus(LastBackupStatus(1_700_000_200_000L, 7, 9L, true, null))
            assertThat(prefs.lastBackupStatus.first()!!.error).isNull()
        }

    @Test
    fun `xml backup names are 14 ascii digits and parse back, temporary files never match`() {
        val base = BackupFileNames.xmlBase(1_790_000_000_000L)
        assertThat(base).matches("jubudu-sms-[0-9]{14}")
        val xml = BackupFileNames.xmlFile(base)
        val extras = BackupFileNames.extrasFile(base)
        assertThat(BackupFileNames.xmlBaseOf(xml)).isEqualTo(base)
        assertThat(BackupFileNames.extrasBaseOf(extras)).isEqualTo(base)
        assertThat(BackupFileNames.xmlBaseOf(xml + BackupFileNames.TEMP_SUFFIX)).isNull()
        assertThat(BackupFileNames.extrasBaseOf(extras + BackupFileNames.TEMP_SUFFIX)).isNull()
        assertThat(BackupFileNames.isXmlTemp(xml + BackupFileNames.TEMP_SUFFIX)).isTrue()
        assertThat(BackupFileNames.isXmlTemp(xml)).isFalse()
        assertThat(BackupFileNames.xmlBaseOf("sms-20260101123456.xml")).isNull()
        assertThat(BackupFileNames.originalXmlBaseOf("sms-20260101123456.xml")).isEqualTo("sms-20260101123456")
        assertThat(BackupFileNames.originalXmlBaseOf("sms-2026.xml")).isNull()
        assertThat(BackupFileNames.xmlBaseOf("jubudu-sms-2026.xml")).isNull()
        assertThat(BackupFileNames.xmlBaseOf("jubudu-backup-202608091011.json")).isNull()
    }
}
