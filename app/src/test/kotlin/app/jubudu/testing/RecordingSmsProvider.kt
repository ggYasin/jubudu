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
 * Stand-in for the phone's SMS store (`content://sms`) that records every
 * delete, insert and update it receives. Register it with [install]; the
 * recorded state lives in the companion and is cleared by [install].
 */
class RecordingSmsProvider : ContentProvider() {
    override fun onCreate() = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? {
        val id = uri.lastPathSegment?.toLongOrNull()
        val row = rows[id]
        // Honors the projection (body and date by default); "address" comes from [addresses].
        val columns = projection?.map { it.toString() }?.toTypedArray() ?: arrayOf("body", "date")
        return MatrixCursor(columns).apply {
            if (row != null) {
                addRow(
                    columns
                        .map<String, Any?> {
                            when (it) {
                                "address" -> addresses[id]
                                "body" -> row.first
                                "date" -> row.second
                                "_id" -> id
                                else -> null
                            }
                        }.toTypedArray(),
                )
            }
        }
    }

    override fun getType(uri: Uri): String? = null

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri? {
        inserts += values ?: ContentValues()
        return Uri.parse("content://sms/${nextId++}")
    }

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int {
        deleted += selectionArgs.orEmpty().map(String::toLong)
        return selectionArgs?.size ?: 0
    }

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int {
        updates += uri to (values ?: ContentValues())
        return if (uri.lastPathSegment?.toLongOrNull() in existingIds) 1 else 0
    }

    companion object {
        val deleted = mutableListOf<Long>()
        val inserts = mutableListOf<ContentValues>()
        val updates = mutableListOf<Pair<Uri, ContentValues>>()

        /** Row ids [update] reports as existing (returns 1 for them, 0 otherwise). */
        val existingIds = mutableSetOf<Long>()

        /** Rows [query] finds: id to (body, date). */
        val rows = mutableMapOf<Long, Pair<String, Long>>()

        /** Addresses of [rows] (id to address), served for the "address" column. */
        val addresses = mutableMapOf<Long, String>()
        var nextId = 900L

        /** Registers the provider for `content://sms` and makes the app the SMS role holder. */
        fun install(context: Context) {
            deleted.clear()
            inserts.clear()
            updates.clear()
            existingIds.clear()
            rows.clear()
            addresses.clear()
            nextId = 900L
            Robolectric.setupContentProvider(RecordingSmsProvider::class.java, "sms")
            val roles = shadowOf(context.getSystemService(RoleManager::class.java))
            roles.addAvailableRole(RoleManager.ROLE_SMS)
            roles.addHeldRole(RoleManager.ROLE_SMS)
        }
    }
}
