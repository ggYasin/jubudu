package app.jubudu.data.backup.xml

import java.security.MessageDigest

/**
 * Duplicate rules for restore, from the format notes (section 5.3).
 *
 * An incoming SMS duplicates an existing one iff all hold:
 * 1. dates: the existing date equals the incoming date, or the incoming date
 *    truncated to whole seconds (some stores keep seconds only);
 * 2. bodies equal (null and empty are the same);
 * 3. addresses match loosely, see [addressesMatch].
 * `type`, `read`, `sub_id` and thread are NOT compared. As in the original, an
 * existing candidate with equal date and body but an EMPTY address ends the
 * check as "not a duplicate".
 *
 * Deliberate differences from the original (its pitfalls table): Persian and
 * Arabic-Indic digits are folded to ASCII before addresses are compared; bodies
 * are compared after the same cleaning the writer applies ([XmlText.sanitize]),
 * on BOTH sides, so a row whose control characters were dropped in the file
 * still matches the original; MMS can also compare a content key.
 */
object DuplicateDetection {
    fun truncateToSeconds(dateMillis: Long): Long = dateMillis / 1000L * 1000L

    fun normalizeDigits(s: String): String {
        if (s.none { it in '۰'..'۹' || it in '٠'..'٩' }) return s
        val sb = StringBuilder(s.length)
        for (c in s) {
            sb.append(
                when (c) {
                    in '۰'..'۹' -> '0' + (c - '۰')
                    in '٠'..'٩' -> '0' + (c - '٠')
                    else -> c
                },
            )
        }
        return sb.toString()
    }

    private fun strip(s: String): String = s.filterNot { it == '-' || it == '+' || it == '(' || it == ')' || it == ' ' }

    /** Loose address equality: raw, punctuation-stripped, or country-code variant. */
    fun addressesMatch(
        a: String,
        b: String,
    ): Boolean {
        val x = normalizeDigits(a)
        val y = normalizeDigits(b)
        if (x == y) return true
        if (strip(x) == strip(y) && strip(x).isNotEmpty()) return true
        return countryVariant(x, y) || countryVariant(y, x)
    }

    private fun countryVariant(
        international: String,
        national: String,
    ): Boolean {
        val i = international.trim()
        if (!i.startsWith("+")) return false
        val digits = strip(i)
        if (digits.isEmpty() || !digits.all { it.isDigit() }) return false
        val n = strip(national)
        if (n.isEmpty() || !n.all { it.isDigit() } || national.trim().startsWith("+")) return false
        val len = callingCodeLength(digits)
        if (digits.length - len < 7) return false
        val rest = digits.substring(len)
        return n == rest || n == "0$rest"
    }

    /** Two-digit country calling codes (ITU E.164); every other code except 1 and 7 has three digits. */
    private val TWO_DIGIT_CODES: Set<String> =
        setOf(
            "20",
            "27",
            "30",
            "31",
            "32",
            "33",
            "34",
            "36",
            "39",
            "40",
            "41",
            "43",
            "44",
            "45",
            "46",
            "47",
            "48",
            "49",
            "51",
            "52",
            "53",
            "54",
            "55",
            "56",
            "57",
            "58",
            "60",
            "61",
            "62",
            "63",
            "64",
            "65",
            "66",
            "81",
            "82",
            "84",
            "86",
            "90",
            "91",
            "92",
            "93",
            "94",
            "95",
            "98",
        )

    /** Length (1 to 3) of the country calling code at the start of [digits] (international form without `+`). */
    fun callingCodeLength(digits: String): Int =
        when {
            digits.startsWith("1") || digits.startsWith("7") -> 1
            digits.length >= 2 && digits.substring(0, 2) in TWO_DIGIT_CODES -> 2
            else -> 3
        }

    /** First 8 bytes of SHA-256 of the UTF-8 body, as in the original's index. */
    fun bodyHash(body: String?): Long {
        val d = MessageDigest.getInstance("SHA-256").digest(XmlText.sanitize(body ?: "").toByteArray(Charsets.UTF_8))
        var h = 0L
        for (i in 0 until 8) h = h shl 8 or (d[i].toLong() and 0xFF)
        return h
    }

    /** Stateless check against one existing row; see the class notes. Returns true only for a match. */
    fun smsMatches(
        existingDate: Long,
        existingBody: String?,
        existingAddress: String?,
        date: Long,
        body: String?,
        address: String?,
    ): Boolean {
        if (existingDate != date && existingDate != truncateToSeconds(date)) return false
        if (XmlText.sanitize(existingBody ?: "") != XmlText.sanitize(body ?: "")) return false
        val ea = existingAddress ?: ""
        if (ea.isEmpty()) return false
        return addressesMatch(ea, address ?: "")
    }

    /**
     * MMS rule: same date in SECONDS and ids compatible: `m_id` both non-empty
     * and equal, or (a `tr_id` is missing or they match) and (an `m_id` is
     * missing or they match). Two MMS in one second with no ids at all are
     * therefore treated as duplicates, as in the original, UNLESS both sides
     * give a content key ([BackupXmlMapping.mmsContentKey]) and the keys differ:
     * then they are different messages. Files written by this app always carry
     * an `m_id` (deterministic), so this only matters for foreign files and rows.
     */
    fun mmsMatches(
        existingDateSeconds: Long,
        existingMid: String?,
        existingTrid: String?,
        dateSeconds: Long,
        mid: String?,
        trid: String?,
        existingContentKey: String? = null,
        contentKey: String? = null,
    ): Boolean {
        if (existingDateSeconds != dateSeconds) return false
        if (existingContentKey != null && contentKey != null && existingContentKey != contentKey) return false
        val em = existingMid.orEmpty()
        val m = mid.orEmpty()
        if (em.isNotEmpty() && m.isNotEmpty() && em == m) return true
        val et = existingTrid.orEmpty()
        val t = trid.orEmpty()
        val tridOk = et.isEmpty() || t.isEmpty() || sameTrid(et, t)
        val midOk = em.isEmpty() || m.isEmpty() || em == m
        return tridOk && midOk
    }

    private fun sameTrid(
        a: String,
        b: String,
    ): Boolean {
        if (a == b) return true

        fun rest(s: String) = s.removePrefix("proto:").removePrefix("smsbr-")
        val bothPrefixed = (a.startsWith("proto:") || a.startsWith("smsbr-")) && (b.startsWith("proto:") || b.startsWith("smsbr-"))
        return bothPrefixed && rest(a) == rest(b)
    }
}

/**
 * In-memory duplicate index for a restore: fill it once from the existing
 * messages, then ask [isDuplicate] per incoming record and [add] what was
 * inserted so duplicates inside the backup files are caught too. Per row it
 * keeps a 64-bit body hash and an interned address, not the body.
 */
class SmsDuplicateIndex {
    private class Entry(
        val bodyHash: Long,
        val address: String,
    )

    private val byDate = HashMap<Long, MutableList<Entry>>()
    private val addressPool = HashMap<String, String>()

    var size: Int = 0
        private set

    fun add(
        date: Long,
        body: String?,
        address: String?,
    ) {
        val a = address ?: ""
        val pooled = addressPool.getOrPut(a) { a }
        byDate.getOrPut(date) { ArrayList(1) } += Entry(DuplicateDetection.bodyHash(body), pooled)
        size++
    }

    fun isDuplicate(
        date: Long,
        body: String?,
        address: String?,
    ): Boolean {
        val h = DuplicateDetection.bodyHash(body)
        val inAddress = address ?: ""
        val seconds = DuplicateDetection.truncateToSeconds(date)
        val keys = if (seconds == date) longArrayOf(date) else longArrayOf(date, seconds)
        for (k in keys) {
            val list = byDate[k] ?: continue
            for (e in list) {
                if (e.bodyHash != h) continue
                if (e.address.isEmpty()) return false // original: ends the check as "not duplicate"
                if (DuplicateDetection.addressesMatch(e.address, inAddress)) return true
            }
        }
        return false
    }

    /** Checks and, when new, records the message in one step; returns true when it was a duplicate. */
    fun checkAndAdd(
        date: Long,
        body: String?,
        address: String?,
    ): Boolean {
        if (isDuplicate(date, body, address)) return true
        add(date, body, address)
        return false
    }
}

/**
 * In-memory MMS duplicate index (rule of [DuplicateDetection.mmsMatches]): keyed by the
 * date in whole seconds; keeps ids and content key per row, never the content.
 */
class MmsDuplicateIndex {
    private class Entry(
        val mid: String?,
        val trid: String?,
        val contentKey: String?,
    )

    private val bySecond = HashMap<Long, MutableList<Entry>>()

    var size: Int = 0
        private set

    fun add(
        dateSeconds: Long,
        mid: String?,
        trid: String?,
        contentKey: String? = null,
    ) {
        bySecond.getOrPut(dateSeconds) { ArrayList(1) } += Entry(mid, trid, contentKey)
        size++
    }

    fun isDuplicate(
        dateSeconds: Long,
        mid: String?,
        trid: String?,
        contentKey: String? = null,
    ): Boolean =
        bySecond[dateSeconds]?.any {
            DuplicateDetection.mmsMatches(dateSeconds, it.mid, it.trid, dateSeconds, mid, trid, it.contentKey, contentKey)
        } ?: false

    /** Checks and, when new, records the message; returns true when it was a duplicate. */
    fun checkAndAdd(
        dateSeconds: Long,
        mid: String?,
        trid: String?,
        contentKey: String? = null,
    ): Boolean {
        if (isDuplicate(dateSeconds, mid, trid, contentKey)) return true
        add(dateSeconds, mid, trid, contentKey)
        return false
    }

    /** Convenience for a restored message: date in seconds from its millisecond date. */
    fun checkAndAdd(m: RestoredMessage): Boolean = checkAndAdd(m.date / 1000L, m.mmsMessageId, m.mmsTransactionId, m.mmsContentKey)
}
