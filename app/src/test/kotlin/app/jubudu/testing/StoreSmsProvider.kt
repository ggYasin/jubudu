package app.jubudu.testing

import android.app.role.RoleManager
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf

/**
 * A stand-in for the phone's SMS store (`content://sms`) that really keeps rows: insert adds a row (and calls
 * [afterInsert]), query returns the rows, delete and update are only recorded. Invented data only.
 */
class StoreSmsProvider : ContentProvider() {
    override fun onCreate() = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor =
        MatrixCursor(arrayOf("_id", "date", "body", "address", "type")).apply {
            synchronized(rows) { rows.forEach { addRow(arrayOf<Any?>(it.id, it.date, it.body, it.address, it.type)) } }
        }

    override fun getType(uri: Uri): String? = null

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri? {
        val v = values ?: ContentValues()
        val id: Long
        val count: Int
        synchronized(rows) {
            id = nextId++
            rows += Row(id, v.getAsLong("date") ?: 0L, v.getAsString("body"), v.getAsString("address"), v.getAsInteger("type") ?: 1)
            count = rows.size
            inserted++
        }
        afterInsert?.invoke(inserted)
        return Uri.parse("content://sms/$id")
    }

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int {
        deleted += selectionArgs.orEmpty().mapNotNull { it.toLongOrNull() }
        return 0
    }

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int {
        updates += uri
        return 0
    }

    class Row(
        val id: Long,
        val date: Long,
        val body: String?,
        val address: String?,
        val type: Int = 1,
    )

    companion object {
        val rows = mutableListOf<Row>()
        val deleted = mutableListOf<Long>()
        val updates = mutableListOf<Uri>()
        var inserted = 0
        var nextId = 900L

        /** Called after every insert with the number of inserts so far (may cancel a job, block or throw). */
        @Volatile var afterInsert: ((Int) -> Unit)? = null

        fun install(
            context: Context,
            asDefaultApp: Boolean = true,
        ) {
            rows.clear()
            deleted.clear()
            updates.clear()
            inserted = 0
            nextId = 900L
            afterInsert = null
            Robolectric.setupContentProvider(StoreSmsProvider::class.java, "sms")
            if (asDefaultApp) {
                val roles = shadowOf(context.getSystemService(RoleManager::class.java))
                roles.addAvailableRole(RoleManager.ROLE_SMS)
                roles.addHeldRole(RoleManager.ROLE_SMS)
            }
        }
    }
}

/** A stand-in for the phone's MMS store: rows with date (seconds), `m_id` and `tr_id`. */
class StoreMmsProvider : ContentProvider() {
    override fun onCreate() = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor =
        MatrixCursor(arrayOf("date", "m_id", "tr_id")).apply { rows.forEach { addRow(arrayOf<Any?>(it.first, it.second, it.third)) } }

    override fun getType(uri: Uri): String? = null

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri? = null

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ) = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ) = 0

    companion object {
        val rows = mutableListOf<Triple<Long, String?, String?>>()

        fun install() {
            rows.clear()
            Robolectric.setupContentProvider(StoreMmsProvider::class.java, "mms")
        }
    }
}
