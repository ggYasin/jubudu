package app.jubudu.data.repository

import app.jubudu.data.backup.xml.DuplicateDetection
import app.jubudu.data.db.RestoreDao
import app.jubudu.diagnostics.Diag
import app.jubudu.diagnostics.DiagField.Companion.count

/**
 * Links, instead of duplicating, a message the phone's store now holds to the app-only copy a restore wrote
 * earlier (a restore without the default-SMS role gives its rows a synthetic NEGATIVE `systemSmsId`).
 *
 * Called by the import path on each page before it inserts. A provider row that equals an app-only row by the
 * engine's rule (same second, same text, loosely the same number) is dropped from the page and the app row gets
 * the provider id: one message, now backed by the phone's store. Only a row whose id is negative is ever changed,
 * and only its `systemSmsId`. Costs one cheap existence query per page when there are no app-only rows.
 */
internal class AppOnlyLinker(
    private val dao: RestoreDao,
) {
    suspend fun withoutLinked(page: List<ImportedSmsRow>): List<ImportedSmsRow> {
        if (page.isEmpty() || !dao.hasAppOnlySms()) return page
        val taken = HashSet<Long>()
        var linked = 0
        val kept =
            page.filter { row ->
                if (row.systemSmsId <= 0L) return@filter true
                val second = DuplicateDetection.truncateToSeconds(row.timestampMs)
                val hash = DuplicateDetection.bodyHash(row.body)
                val hit =
                    dao
                        .appOnlySmsBetween(second, second + SECOND_MS - 1)
                        .firstOrNull {
                            it.id !in taken &&
                                DuplicateDetection.bodyHash(it.body) == hash &&
                                DuplicateDetection.addressesMatch(it.sender, row.sender)
                        } ?: return@filter true
                if (dao.linkAppOnly(hit.id, row.systemSmsId) == 1) {
                    taken += hit.id
                    linked++
                    false
                } else {
                    true
                }
            }
        if (linked > 0) Diag.i("AppOnlyLinker", "linked app-only messages", count("linked", linked))
        return kept
    }

    private companion object {
        const val SECOND_MS = 1000L
    }
}
