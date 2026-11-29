package app.jubudu.domain.model

/**
 * How many finished message backups are kept in the backup folder. A backup
 * is the XML file together with its side file and counts once. [count] null
 * keeps every backup.
 */
enum class BackupKeep(
    val count: Int?,
) {
    KEEP_2(2),
    KEEP_3(3),
    KEEP_5(5),
    KEEP_10(10),
    ALL(null),
    ;

    companion object {
        val DEFAULT = KEEP_5
    }
}
