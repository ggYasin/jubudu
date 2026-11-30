package app.jubudu.domain.iranrules

import app.jubudu.domain.text.PersianText
import java.util.regex.Pattern

/** The sender classes of rules-port-spec 2.2. Header lists of the pack (`senders`, `not_senders`, `structural`) use [key]. */
enum class IranSenderType(
    val key: String,
) {
    ALPHA("alpha"),
    MOBILE("mobile"),
    BULK("bulk"),
    LANDLINE("landline"),
    SHORT("short"),
    ;

    /** `plainNumber(type)` of spec 2.2: every class that is a number and not an alphanumeric id. */
    val isPlainNumber: Boolean get() = this != ALPHA

    companion object {
        private val BULK_PREFIXES = listOf("1000", "2000", "3000", "5000", "9000", "3333", "2001", "2100", "5001")

        /**
         * `senderType(sender)` of spec 2.2. Any ASCII letter: alpha; no digit at all (a name in Persian letters, an empty sender): alpha too. Otherwise the digits (Persian digits folded) after removing
         * one `0098`, `98` or `0` prefix: 10 digits starting 9[0-5,9] mobile; a bulk prefix and 6 or more digits bulk; 10 digits
         * starting 1-8 landline; anything else short. The tests run in this order (a 10-digit number that is both mobile-shaped and
         * bulk-prefixed, such as `9000...`, is mobile: the listed order of the spec).
         */
        fun of(sender: String): IranSenderType {
            val folded = PersianText.normalizeText(sender)
            if (folded.any { it in 'a'..'z' || it in 'A'..'Z' }) return ALPHA
            var digits = folded.filter { it in '0'..'9' }
            if (digits.isEmpty()) return ALPHA
            digits =
                when {
                    digits.startsWith("0098") -> digits.substring(4)
                    digits.startsWith("98") -> digits.substring(2)
                    digits.startsWith("0") -> digits.substring(1)
                    else -> digits
                }
            return when {
                digits.length == 10 && digits[0] == '9' && digits[1] in "012345" + "9" -> MOBILE
                digits.length >= 6 && BULK_PREFIXES.any { digits.startsWith(it) } -> BULK
                digits.length == 10 && digits[0] in '1'..'8' -> LANDLINE
                else -> SHORT
            }
        }

        fun fromKey(key: String): IranSenderType? = entries.firstOrNull { it.key == key.trim().lowercase() }
    }
}

/** One link found in a rule text: where it is and the host it names. */
class IranLink(
    val start: Int,
    val end: Int,
    /** Lower case, without a leading `www.`, user info, port, path and trailing dots. */
    val host: String,
)

/**
 * Link detection and link domains (rules-port-spec 2.2). The spec calls the pattern "the lab's LINK pattern" and does not print
 * it; this is the reading chosen here (see docs/adding-rules.md): `http(s)://host`, `www.host`, or a bare `host.tld` whose tld is
 * known (the built-in list plus every tld the pack itself uses in link hosts and brand domains). Hosts are ASCII; a Persian letter
 * ends the host. A name directly after `@` is an e-mail address, not a link.
 */
class IranLinkScanner(
    extraTlds: Set<String> = emptySet(),
) {
    private val pattern: Pattern

    init {
        val tlds = (BASE_TLDS + extraTlds).filter { t -> t.isNotEmpty() && t.all { it in 'a'..'z' } }.toSortedSet().toList()
        val label = "[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?"
        val host = "(?:$label\\.)+$label"
        val tld = tlds.joinToString("|") { t -> t.map { c -> "[" + c + c.uppercaseChar() + "]" }.joinToString("") }
        val scheme = "[hH][tT][tT][pP][sS]?://"
        val www = "[wW][wW][wW]\\."
        val bare = "(?:[A-Za-z0-9-]+\\.)+(?:$tld)(?![A-Za-z0-9-])"
        pattern =
            Pattern.compile(
                "(?<![A-Za-z0-9@._-])(?:$scheme(?:[^ \\t\\n/?#]*@)?$host|$www$host|$bare)",
            )
    }

    /** Every link of [t] in text order. */
    fun links(t: String): List<IranLink> {
        val m = pattern.matcher(t)
        val out = ArrayList<IranLink>()
        while (m.find()) {
            val raw = m.group()
            var h = raw
            val schemeEnd = h.indexOf("://")
            if (schemeEnd >= 0) h = h.substring(schemeEnd + 3)
            h = h.substringAfterLast('@').lowercase().trimEnd('.')
            if (h.startsWith("www.")) h = h.substring(4)
            if (h.isNotEmpty()) out.add(IranLink(m.start(), m.end(), h))
        }
        return out
    }

    companion object {
        private val SECOND_LEVEL = setOf("co", "ac", "gov", "org", "net", "sch", "id")

        private val BASE_TLDS =
            setOf(
                "ir",
                "com",
                "net",
                "org",
                "info",
                "biz",
                "io",
                "co",
                "me",
                "ly",
                "link",
                "app",
                "xyz",
                "ai",
                "shop",
                "online",
                "site",
                "store",
                "top",
                "ink",
                "tv",
                "cc",
                "ws",
                "gl",
                "eu",
                "ac",
                "gov",
                "edu",
                "ae",
                "tr",
                "pro",
                "club",
                "live",
                "ml",
                "tk",
                "cf",
                "ga",
                "gq",
                "click",
                "fun",
                "vip",
                "life",
                "world",
                "today",
                "cloud",
                "page",
                "dev",
                "mobi",
            )

        /** `d` of spec 2.2: the last two labels of [host], or three when the second last is `co ac gov org net sch id`. Null for an IP address or one label. */
        fun registrableDomain(host: String): String? {
            val parts = host.split('.')
            if (parts.size < 2 || parts.any { it.isEmpty() }) return null
            if (parts.all { p -> p.all { it in '0'..'9' } }) return null
            return if (parts.size >= 3 &&
                parts[parts.size - 2] in SECOND_LEVEL
            ) {
                parts.takeLast(3).joinToString(".")
            } else {
                parts.takeLast(2).joinToString(".")
            }
        }
    }
}
