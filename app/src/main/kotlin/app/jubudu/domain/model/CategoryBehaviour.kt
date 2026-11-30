package app.jubudu.domain.model

/** What an arriving message of a category does to the notification shade (F26). */
enum class CategoryNotify {
    /** The normal alerting notification. */
    ON,

    /** A quiet notification (no sound, no pop-up) that waits in the shade. */
    SILENT,

    /** No notification at all. */
    OFF,
}

/** The settings of one category: how it notifies, and whether it is marked read on arrival. */
data class CategoryBehaviour(
    val notify: CategoryNotify = CategoryNotify.ON,
    val markRead: Boolean = false,
)

/**
 * "What happens to messages of category X" (F26). Spam arrives without a notification and is marked read; Promotions arrive
 * without a notification and stay unread; every other category keeps today's behaviour. Stored as one string,
 * `CATEGORY:NOTIFY:READ` joined by commas, only for categories that differ from the default.
 */
object CategoryBehaviours {
    /** The categories the settings screen lists, in this order. Codes (OTP) follow the code delivery rules instead. */
    val CONFIGURABLE = listOf(Category.SPAM, Category.PROMOTIONAL, Category.UNKNOWN, Category.IMPORTANT, Category.PERSONAL)

    val DEFAULT_OTHER = CategoryBehaviour()

    val DEFAULTS: Map<Category, CategoryBehaviour> =
        mapOf(
            Category.SPAM to CategoryBehaviour(CategoryNotify.OFF, markRead = true),
            Category.PROMOTIONAL to CategoryBehaviour(CategoryNotify.OFF, markRead = false),
        )

    /** Every category on and unread: the behaviour before F26, for tests and callers that never configure it. */
    val LEGACY: Map<Category, CategoryBehaviour> = Category.entries.associateWith { CategoryBehaviour() }

    fun of(
        map: Map<Category, CategoryBehaviour>,
        category: Category,
    ): CategoryBehaviour = map[category] ?: DEFAULTS[category] ?: DEFAULT_OTHER

    /** Overrides over the defaults; unknown or malformed entries are ignored. */
    fun decode(stored: String?): Map<Category, CategoryBehaviour> {
        val out = HashMap(DEFAULTS)
        for (part in stored.orEmpty().split(',')) {
            val f = part.split(':')
            if (f.size != 3) continue
            val category = Category.entries.firstOrNull { it.name == f[0] } ?: continue
            val notify = CategoryNotify.entries.firstOrNull { it.name == f[1] } ?: continue
            val read = f[2].toBooleanStrictOrNull() ?: continue
            out[category] = CategoryBehaviour(notify, read)
        }
        return out
    }

    fun encode(map: Map<Category, CategoryBehaviour>): String =
        map.entries
            .filter { (c, b) -> b != (DEFAULTS[c] ?: DEFAULT_OTHER) }
            .sortedBy { it.key.name }
            .joinToString(",") { (c, b) -> "${c.name}:${b.notify.name}:${b.markRead}" }
}
