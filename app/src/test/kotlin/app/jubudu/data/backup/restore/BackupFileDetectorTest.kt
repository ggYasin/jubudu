package app.jubudu.data.backup.restore

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Files are told apart by STRUCTURE, never by name or first character. */
@RunWith(RobolectricTestRunner::class)
class BackupFileDetectorTest {
    private fun kind(text: String) = BackupFileDetector.detect { text.byteInputStream() }

    @Test
    fun `an sms backup xml with or without declaration and bom is xml`() {
        assertThat(
            kind("<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>\n<smses count=\"1\">\n</smses>"),
        ).isEqualTo(BackupFileKind.XML)
        assertThat(kind("  <smses count=\"0\"></smses>")).isEqualTo(BackupFileKind.XML)
    }

    @Test
    fun `other xml is not recognised`() {
        assertThat(kind("<?xml version='1.0'?><html><body>x</body></html>")).isEqualTo(BackupFileKind.UNKNOWN)
    }

    @Test
    fun `an old full json backup is recognised by its keys`() {
        assertThat(kind("""{"formatVersion":1,"createdAt":1,"messages":[],"accounts":[]}""")).isEqualTo(BackupFileKind.OLD_JSON)
        assertThat(kind("""{"createdAt":1,"messages":[{"id":1}],"formatVersion":1}""")).isEqualTo(BackupFileKind.OLD_JSON)
    }

    @Test
    fun `the data file is recognised even with empty lists`() {
        assertThat(
            kind("""{"format":"jubudu-data","version":1,"createdAt":1,"accounts":[],"transactions":[],"reminders":[],"pins":[]}"""),
        ).isEqualTo(BackupFileKind.DATA)
    }

    @Test
    fun `the extras side file is recognised with and without its header line`() {
        assertThat(
            kind("""{"format":"jubudu-extras","version":1,"backupSet":"x"}""" + "\n" + """{"key":"s:1:2:3"}"""),
        ).isEqualTo(BackupFileKind.EXTRAS)
        assertThat(kind("""{"key":"s:1:2:3","category":"SPAM"}""")).isEqualTo(BackupFileKind.EXTRAS)
    }

    @Test
    fun `a settings backup and anything else are rejected as such`() {
        assertThat(kind("""{"type":"jubudu-settings","formatVersion":1,"settings":{},"rules":{}}""")).isEqualTo(BackupFileKind.SETTINGS)
        assertThat(kind("""{"hello":"world"}""")).isEqualTo(BackupFileKind.UNKNOWN)
        assertThat(kind("""[1,2,3]""")).isEqualTo(BackupFileKind.UNKNOWN)
        assertThat(kind("just some text")).isEqualTo(BackupFileKind.UNKNOWN)
        assertThat(kind("")).isEqualTo(BackupFileKind.UNKNOWN)
        assertThat(kind("""{"format":"something-else","messages":[]}""")).isEqualTo(BackupFileKind.UNKNOWN)
    }
}
