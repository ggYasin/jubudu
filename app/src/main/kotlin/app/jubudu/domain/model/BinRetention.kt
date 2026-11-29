package app.jubudu.domain.model

/**
 * How long a message rests in the recycle bin before the daily purge
 * hard-deletes it (Settings > Messages > "Keep deleted messages for").
 * [days] is null for [FOREVER]: nothing is purged automatically.
 */
enum class BinRetention(
    val days: Int?,
) {
    DAYS_7(7),
    DAYS_30(30),
    DAYS_90(90),
    FOREVER(null),
    ;

    /** Bin rows deleted before this instant are expired; null when nothing ever expires. */
    fun cutoffMs(nowMs: Long): Long? = days?.let { nowMs - it * MS_PER_DAY }

    /** The instant a row binned at [deletedAtMs] is purged, or null for [FOREVER]. */
    fun purgeAtMs(deletedAtMs: Long): Long? = days?.let { deletedAtMs + it * MS_PER_DAY }

    companion object {
        val DEFAULT = DAYS_30
        private const val MS_PER_DAY = 24L * 60 * 60 * 1000
    }
}
