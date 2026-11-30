package app.jubudu.data.backup.restore

import android.util.JsonReader
import android.util.JsonToken
import java.io.InputStream
import java.io.InputStreamReader

/** What a picked or listed file is, decided by its STRUCTURE (never by its name or its first character). */
enum class BackupFileKind {
    /** An SMS Backup & Restore XML file (`<smses>`), written by this app or by the original app. */
    XML,

    /** The old full JSON backup of this app (`formatVersion`, `messages`, ...). */
    OLD_JSON,

    /** The `jubudu-data` file (accounts, transactions, reminders, pins, rules; no messages). */
    DATA,

    /** The `jubudu-extras` side file of an XML backup. */
    EXTRAS,

    /** A settings backup (restored from Settings, not here). */
    SETTINGS,
    UNKNOWN,
}

/**
 * Recognises a backup file positively. Anything that matches no shape is [BackupFileKind.UNKNOWN] and is
 * rejected by the screen. A JSON file is read key by key (streaming): `format` decides for the data and
 * extras files; the old backup is a document with `messages` or `formatVersion` and NO `format` key.
 */
object BackupFileDetector {
    private const val HEAD_BYTES = 4096
    private val BOM = 0xFEFF.toChar()

    fun detect(open: () -> InputStream?): BackupFileKind =
        try {
            val head = ByteArray(HEAD_BYTES)
            val n =
                open()?.use { s ->
                    var read = 0
                    while (read < head.size) {
                        val r = s.read(head, read, head.size - read)
                        if (r < 0) break
                        read += r
                    }
                    read
                } ?: return BackupFileKind.UNKNOWN
            val text = String(head, 0, n, Charsets.UTF_8).trimStart(BOM, ' ', '\n', '\r', '\t')
            when {
                text.startsWith("<") -> if (looksLikeSmsXml(text)) BackupFileKind.XML else BackupFileKind.UNKNOWN
                text.startsWith("{") -> open()?.use { detectJson(it) } ?: BackupFileKind.UNKNOWN
                else -> BackupFileKind.UNKNOWN
            }
        } catch (e: Exception) {
            BackupFileKind.UNKNOWN
        }

    private fun looksLikeSmsXml(head: String): Boolean = Regex("""<smses[\s>]""").containsMatchIn(head)

    private fun detectJson(input: InputStream): BackupFileKind {
        val reader = JsonReader(InputStreamReader(input, Charsets.UTF_8))
        reader.isLenient = true
        var format: String? = null
        var hasMessages = false
        var hasFormatVersion = false
        var hasSettings = false
        var type: String? = null
        var hasKey = false
        reader.beginObject()
        while (reader.hasNext()) {
            when (val name = reader.nextName()) {
                "format" -> {
                    format = if (reader.peek() == JsonToken.STRING) reader.nextString() else reader.skipValue().let { "?" }
                }

                "type" -> {
                    type = if (reader.peek() == JsonToken.STRING) reader.nextString() else reader.skipValue().let { null }
                }

                "messages" -> {
                    hasMessages = reader.peek() == JsonToken.BEGIN_ARRAY
                    reader.skipValue()
                }

                "formatVersion" -> {
                    hasFormatVersion = true
                    reader.skipValue()
                }

                "settings" -> {
                    hasSettings = true
                    reader.skipValue()
                }

                "key" -> {
                    hasKey = true
                    reader.skipValue()
                }

                else -> {
                    reader.skipValue()
                    if (name.isEmpty()) return BackupFileKind.UNKNOWN
                }
            }
        }
        return when {
            format == "jubudu-data" -> BackupFileKind.DATA
            format == "jubudu-extras" -> BackupFileKind.EXTRAS
            format != null -> BackupFileKind.UNKNOWN
            hasSettings || type == "jubudu-settings" || type == "clearsms-settings" -> BackupFileKind.SETTINGS
            hasKey -> BackupFileKind.EXTRAS
            hasMessages || hasFormatVersion -> BackupFileKind.OLD_JSON
            else -> BackupFileKind.UNKNOWN
        }
    }
}
