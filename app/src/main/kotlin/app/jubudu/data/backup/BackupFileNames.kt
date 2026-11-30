package app.jubudu.data.backup

import java.text.SimpleDateFormat
import java.time.Instant
import java.time.ZoneId
import java.util.Date
import java.util.Locale

/**
 * The single source of backup file names, all carrying a `yyyyMMddHHmm`
 * timestamp suffix (e.g. `jubudu-settings-202608091011.json`) so
 * successive backups never overwrite each other and sort chronologically
 * by plain name ordering.
 *
 * Manual exports and the automatic worker share this object; the worker
 * additionally prunes old automatic backups per prefix (see
 * [app.jubudu.work.BackupWorker]).
 */
object BackupFileNames {
    /** Manual Settings → "Back up messages" export. */
    const val MANUAL_MESSAGES_PREFIX = "jubudu-backup"

    /** Manual Settings → "Back up settings" export. */
    const val MANUAL_SETTINGS_PREFIX = "jubudu-settings"

    /** Automatic worker: full database export. */
    const val AUTO_MESSAGES_PREFIX = "jubudu-backup-messages"

    /** Automatic worker: settings export. */
    const val AUTO_SETTINGS_PREFIX = "jubudu-backup-settings"

    private const val PATTERN = "yyyyMMddHHmm"

    /** XML message backups: `jubudu-sms-<yyyyMMddHHmmss>.xml` and its `.jubudu-extras.jsonl` side file. */
    const val XML_PREFIX = "jubudu-sms"
    const val XML_EXTENSION = ".xml"
    const val EXTRAS_EXTENSION = ".jubudu-extras.jsonl"

    /** Suffix of a document that is still being written; never a finished backup. */
    const val TEMP_SUFFIX = ".tmp"
    private const val XML_STAMP_LENGTH = 14

    /**
     * Local time as 14 ASCII digits (year to second). Built from the fields with Locale.US on
     * purpose, for the reason given at [timestamp]: [xmlBaseOf] parses the stamp back.
     */
    fun xmlTimestamp(nowMs: Long): String {
        val t = Instant.ofEpochMilli(nowMs).atZone(ZoneId.systemDefault())
        return String.format(Locale.US, "%04d%02d%02d%02d%02d%02d", t.year, t.monthValue, t.dayOfMonth, t.hour, t.minute, t.second)
    }

    /** Base name (no extension) of an XML backup made at [nowMs]. */
    fun xmlBase(nowMs: Long): String = "$XML_PREFIX-${xmlTimestamp(nowMs)}"

    fun xmlFile(base: String): String = base + XML_EXTENSION

    fun extrasFile(base: String): String = base + EXTRAS_EXTENSION

    /** Base name of a FINISHED XML backup file name (`.xml`, 14 digits), or null for anything else, temp files included. */
    fun xmlBaseOf(fileName: String): String? {
        if (!fileName.startsWith("$XML_PREFIX-") || !fileName.endsWith(XML_EXTENSION)) return null
        val stamp = fileName.removePrefix("$XML_PREFIX-").removeSuffix(XML_EXTENSION)
        return if (stamp.length == XML_STAMP_LENGTH && stamp.all(Char::isDigit)) fileName.removeSuffix(XML_EXTENSION) else null
    }

    /**
     * Base name of a file of the original SMS Backup & Restore app (`sms-<yyyyMMddHHmmss>.xml`), or null. Only the restore
     * list uses it; the exporter's pruning must never see these files, so [xmlBaseOf] stays strict.
     */
    fun originalXmlBaseOf(fileName: String): String? {
        if (!fileName.startsWith("sms-") || !fileName.endsWith(XML_EXTENSION)) return null
        val stamp = fileName.removePrefix("sms-").removeSuffix(XML_EXTENSION)
        return if (stamp.length == XML_STAMP_LENGTH && stamp.all(Char::isDigit)) fileName.removeSuffix(XML_EXTENSION) else null
    }

    /** Base name of a finished extras side file name, or null. */
    fun extrasBaseOf(fileName: String): String? {
        if (!fileName.endsWith(EXTRAS_EXTENSION)) return null
        val base = fileName.removeSuffix(EXTRAS_EXTENSION)
        return if (xmlBaseOf(xmlFile(base)) != null) base else null
    }

    /** The small finance and pins file written beside each XML backup: `jubudu-data-<yyyyMMddHHmm>.json`. */
    const val DATA_PREFIX = "jubudu-data"

    /** Name of the data file that belongs to the XML backup [xmlName] (same minute). */
    fun dataFor(xmlName: String): String {
        val stamp = xmlName.removePrefix("$XML_PREFIX-").take(PATTERN.length)
        return "$DATA_PREFIX-$stamp.json"
    }

    /** True for a leftover temporary data file. */
    fun isDataTemp(fileName: String): Boolean = fileName.startsWith("$DATA_PREFIX-") && fileName.endsWith(".json$TEMP_SUFFIX")

    /** True for a leftover temporary document of an XML backup. */
    fun isXmlTemp(fileName: String): Boolean = fileName.startsWith("$XML_PREFIX-") && fileName.endsWith(TEMP_SUFFIX)

    /**
     * DELIBERATELY Locale.US - do not "localize" this. The stamp is part of a
     * FILE NAME that [matches] parses back (exactly 12 ASCII digits) and that
     * must sort and restore identically whatever language the app is later
     * switched to; a locale with its own digits (Arabic-Indic, Devanagari
     * numerals) would produce names the pruner and restore cannot read.
     * It is never shown to the user as text.
     */
    fun timestamp(nowMs: Long): String = SimpleDateFormat(PATTERN, Locale.US).format(Date(nowMs))

    fun manualMessages(nowMs: Long): String = named(MANUAL_MESSAGES_PREFIX, nowMs)

    fun manualSettings(nowMs: Long): String = named(MANUAL_SETTINGS_PREFIX, nowMs)

    fun autoMessages(nowMs: Long): String = named(AUTO_MESSAGES_PREFIX, nowMs)

    fun autoSettings(nowMs: Long): String = named(AUTO_SETTINGS_PREFIX, nowMs)

    /**
     * True when [fileName] is a timestamped backup of the given [prefix].
     * Exact-prefix match: `jubudu-backup-202608091011.json` matches
     * `jubudu-backup` but NOT `jubudu-backup-messages`, because the
     * remainder must be exactly 12 digits + `.json`.
     */
    fun matches(
        prefix: String,
        fileName: String,
    ): Boolean {
        if (!fileName.startsWith("$prefix-") || !fileName.endsWith(".json")) return false
        val stamp = fileName.removePrefix("$prefix-").removeSuffix(".json")
        return stamp.length == PATTERN.length && stamp.all(Char::isDigit)
    }

    private fun named(
        prefix: String,
        nowMs: Long,
    ): String = "$prefix-${timestamp(nowMs)}.json"
}
