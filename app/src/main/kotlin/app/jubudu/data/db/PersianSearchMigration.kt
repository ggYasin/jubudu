package app.jubudu.data.db

import androidx.room.migration.AutoMigrationSpec
import androidx.sqlite.db.SupportSQLiteDatabase
import app.jubudu.data.repository.SenderNormalizer
import app.jubudu.diagnostics.Diag
import app.jubudu.diagnostics.DiagField.Companion.count
import app.jubudu.diagnostics.DiagField.Companion.flag

/**
 * v24 -> v25 (Persian wiring): the schema change adds the nullable columns
 * `searchBody`, `matchedRuleId`, `userCategory`, `userCategoryAt` and the empty
 * `messages_search_fts` index; this spec then
 *
 * 1. **re-keys the threads** ([ThreadRekeyer.rekey]) because the Iran entry in
 *    `PhoneNumberKey` and the digit folding change sender keys (`0912...` and
 *    `+98912...` become one key and their threads merge);
 * 2. **fills `searchBody`** for every row whose search-normalised body differs from
 *    its tokens differ (the rest stay null, see [searchBodyFor]);
 * 3. **rebuilds the new FTS index** (precedent: the 5->6 spec).
 *
 * The Room content-sync triggers are set aside while the rows are rewritten and
 * recreated afterwards, so the bulk update does not pay two index writes per row.
 */
class PersianSearchMigration : AutoMigrationSpec {
    override fun onPostMigrate(db: SupportSQLiteDatabase) {
        val started = System.nanoTime()
        val triggers = detachSyncTriggers(db)
        val rekey: ThreadRekeyer.Result
        val filled: Int
        try {
            rekey = ThreadRekeyer.rekey(db)
            filled = fillSearchBody(db)
        } finally {
            triggers.forEach { db.execSQL(it) }
        }
        // Room's generated migration does not reliably create the content-sync triggers of
        // a NEW external-content FTS table; make sure they exist (same SQL as 25.json).
        ensureSearchSyncTriggers(db)
        // messages_fts is not rebuilt: sender and body do not change and its triggers were
        // detached only while the rows were rewritten, so that index is still consistent.
        db.execSQL("INSERT INTO messages_search_fts(messages_search_fts) VALUES('rebuild')")
        Diag.i(
            TAG,
            "persian search prepared",
            count("rows", rekey.rows),
            count("rekeyedSenders", rekey.rekeyedSenders),
            count("mergedThreads", rekey.mergedThreads),
            count("searchBodies", filled),
            count("ms", (System.nanoTime() - started) / NANOS_PER_MILLI),
            flag("regionKnown", SenderNormalizer.defaultRegion != null),
        )
    }

    private fun ensureSearchSyncTriggers(db: SupportSQLiteDatabase) {
        val t = "room_fts_content_sync_messages_search_fts"
        db.execSQL(
            "CREATE TRIGGER IF NOT EXISTS ${t}_BEFORE_UPDATE BEFORE UPDATE ON `messages` BEGIN " +
                "DELETE FROM `messages_search_fts` WHERE `docid`=OLD.`rowid`; END",
        )
        db.execSQL(
            "CREATE TRIGGER IF NOT EXISTS ${t}_BEFORE_DELETE BEFORE DELETE ON `messages` BEGIN " +
                "DELETE FROM `messages_search_fts` WHERE `docid`=OLD.`rowid`; END",
        )
        db.execSQL(
            "CREATE TRIGGER IF NOT EXISTS ${t}_AFTER_UPDATE AFTER UPDATE ON `messages` BEGIN " +
                "INSERT INTO `messages_search_fts`(`docid`, `searchBody`) VALUES (NEW.`rowid`, NEW.`searchBody`); END",
        )
        db.execSQL(
            "CREATE TRIGGER IF NOT EXISTS ${t}_AFTER_INSERT AFTER INSERT ON `messages` BEGIN " +
                "INSERT INTO `messages_search_fts`(`docid`, `searchBody`) VALUES (NEW.`rowid`, NEW.`searchBody`); END",
        )
    }

    /** Drops Room's FTS content-sync triggers on `messages`; returns their CREATE statements. */
    private fun detachSyncTriggers(db: SupportSQLiteDatabase): List<String> {
        val statements = ArrayList<String>()
        val names = ArrayList<String>()
        val sql =
            "SELECT name, sql FROM sqlite_master WHERE type = 'trigger' AND tbl_name = 'messages' " +
                "AND name LIKE 'room_fts_content_sync_%'"
        db
            .query(sql)
            .use { cursor ->
                while (cursor.moveToNext()) {
                    names += cursor.getString(0)
                    statements += cursor.getString(1)
                }
            }
        names.forEach { db.execSQL("DROP TRIGGER IF EXISTS `$it`") }
        return statements
    }

    private fun fillSearchBody(db: SupportSQLiteDatabase): Int {
        var filled = 0
        var afterId = Long.MIN_VALUE
        val update = db.compileStatement("UPDATE messages SET searchBody = ? WHERE id = ?")
        try {
            while (true) {
                val ids = ArrayList<Long>(PAGE)
                val searchBodies = ArrayList<String?>(PAGE)
                db.query("SELECT id, body FROM messages WHERE id > $afterId ORDER BY id LIMIT $PAGE").use { cursor ->
                    while (cursor.moveToNext()) {
                        ids += cursor.getLong(0)
                        val body = cursor.getString(1)
                        searchBodies += searchBodyFor(body)
                    }
                }
                if (ids.isEmpty()) return filled
                for (i in ids.indices) {
                    val value = searchBodies[i] ?: continue
                    update.clearBindings()
                    update.bindString(1, value)
                    update.bindLong(2, ids[i])
                    update.executeUpdateDelete()
                    filled++
                }
                afterId = ids.last()
            }
        } finally {
            update.close()
        }
    }

    private companion object {
        const val TAG = "PersianSearchMigration"
        const val PAGE = 2000
        const val NANOS_PER_MILLI = 1_000_000L
    }
}
