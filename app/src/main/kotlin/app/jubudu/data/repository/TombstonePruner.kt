package app.jubudu.data.repository

import android.content.Context
import android.net.Uri
import android.provider.BaseColumns
import android.provider.Telephony
import app.jubudu.data.db.ProviderMmsTombstoneDao
import app.jubudu.data.db.ProviderTombstoneDao
import app.jubudu.diagnostics.Diag
import app.jubudu.diagnostics.DiagField.Companion.count
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Drops tombstones whose provider row no longer exists (review L1): such a tombstone hides
 * nothing, but it would still raise the gap probe's maximum and mask a provider id that is
 * reused later. Cheap and bounded: one window of [WINDOW] tombstones per table per run,
 * the window rotating with the day number so every tombstone is visited in time.
 */
@Singleton
class TombstonePruner
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val smsDao: ProviderTombstoneDao,
        private val mmsDao: ProviderMmsTombstoneDao,
    ) {
        /** @return how many tombstones were removed. */
        suspend fun prune(nowMs: Long = System.currentTimeMillis()): Int {
            val day = nowMs / DAY_MS
            var removed = 0
            val smsPage = windowOf(smsDao.count(), day)
            val smsIds = smsDao.idsPage(WINDOW, smsPage)
            val smsGone = goneFromProvider(Telephony.Sms.CONTENT_URI, smsIds)
            if (smsGone.isNotEmpty()) {
                smsDao.deleteByIds(smsGone)
                removed += smsGone.size
            }
            val mmsPage = windowOf(mmsDao.count(), day)
            val mmsIds = mmsDao.idsPage(WINDOW, mmsPage)
            val mmsGone = goneFromProvider(Telephony.Mms.CONTENT_URI, mmsIds)
            if (mmsGone.isNotEmpty()) {
                mmsDao.deleteByIds(mmsGone)
                removed += mmsGone.size
            }
            if (removed > 0) Diag.i(TAG, "pruned stale tombstones", count("removed", removed.toLong()))
            return removed
        }

        private fun windowOf(
            total: Int,
            day: Long,
        ): Int {
            val windows = (total + WINDOW - 1) / WINDOW
            return if (windows <= 1) 0 else (day % windows).toInt() * WINDOW
        }

        /** Ids of [ids] with no provider row; empty when the provider cannot be read (nothing is pruned then). */
        private fun goneFromProvider(
            contentUri: Uri,
            ids: List<Long>,
        ): List<Long> {
            if (ids.isEmpty()) return emptyList()
            val present = HashSet<Long>()
            try {
                SqliteChunker.chunk(ids).forEach { chunk ->
                    val cursor =
                        context.contentResolver.query(
                            contentUri,
                            arrayOf(BaseColumns._ID),
                            "${BaseColumns._ID} IN (${chunk.joinToString(",")})",
                            null,
                            null,
                        ) ?: return emptyList()
                    cursor.use { while (it.moveToNext()) present += it.getLong(0) }
                }
            } catch (e: Exception) {
                Diag.w(TAG, "tombstone prune: provider unreadable", e)
                return emptyList()
            }
            return ids.filter { it !in present }
        }

        private companion object {
            const val TAG = "TombstonePruner"
            const val WINDOW = 400
            const val DAY_MS = 86_400_000L
        }
    }
