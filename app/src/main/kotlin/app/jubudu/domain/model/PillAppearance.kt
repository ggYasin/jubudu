package app.jubudu.domain.model

/**
 * Small built-in icon set for Inbox category tabs (F27). Stored by NAME:
 * add, never rename. [DEFAULT] means "no icon".
 */
enum class PillIcon {
    DEFAULT,
    STAR,
    BANK,
    CART,
    PERSON,
    LOCK,
    WARNING,
    BELL,
    HOME,
    WORK,
    HEART,
    TAG,
}

/**
 * User-chosen display names and icons of the Inbox pills. Display only: the
 * pill (and its category) keeps filtering exactly what it did. Persisted as
 * one string per map; decoding is lenient (unknown pills / icons dropped).
 */
object PillAppearance {
    private const val ENTRY = '\u001E'
    private const val FIELD = '\u001F'
    const val MAX_LABEL = 24

    /** Trims, strips separators and caps length; blank means "use the default name". */
    fun cleanLabel(raw: String): String =
        raw
            .filterNot { it == ENTRY || it == FIELD || it == '\n' }
            .trim()
            .take(MAX_LABEL)

    fun encodeLabels(labels: Map<InboxPill, String>): String =
        labels.entries
            .mapNotNull { (pill, label) -> cleanLabel(label).takeIf { it.isNotEmpty() }?.let { "${pill.name}$FIELD$it" } }
            .joinToString(ENTRY.toString())

    fun decodeLabels(stored: String?): Map<InboxPill, String> =
        decode(stored) { pill, value -> cleanLabel(value).takeIf { it.isNotEmpty() } }

    fun encodeIcons(icons: Map<InboxPill, PillIcon>): String =
        icons.entries
            .filter { it.value != PillIcon.DEFAULT }
            .joinToString(ENTRY.toString()) { "${it.key.name}$FIELD${it.value.name}" }

    fun decodeIcons(stored: String?): Map<InboxPill, PillIcon> =
        decode(stored) { _, value -> PillIcon.entries.firstOrNull { it.name == value }?.takeIf { it != PillIcon.DEFAULT } }

    private fun <V : Any> decode(
        stored: String?,
        parse: (InboxPill, String) -> V?,
    ): Map<InboxPill, V> {
        if (stored.isNullOrEmpty()) return emptyMap()
        val out = linkedMapOf<InboxPill, V>()
        for (entry in stored.split(ENTRY)) {
            val parts = entry.split(FIELD, limit = 2)
            if (parts.size != 2) continue
            val pill = InboxPill.entries.firstOrNull { it.name == parts[0] } ?: continue
            parse(pill, parts[1])?.let { out[pill] = it }
        }
        return out
    }
}
