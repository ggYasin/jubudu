package app.jubudu.data.backup

import app.jubudu.data.iranrules.IranOverlayRepository
import app.jubudu.domain.iranrules.FamilySwitchRow
import app.jubudu.domain.iranrules.IranOverlay
import app.jubudu.domain.iranrules.IranPack
import app.jubudu.domain.iranrules.OverlayPhrases
import app.jubudu.domain.iranrules.OverlayPolicy
import app.jubudu.domain.iranrules.OverlayRow
import app.jubudu.domain.iranrules.PackOutcome
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** The `iranOverlay` section of the settings backup: the user's edits of the Iranian pack (rules-port-spec 5.3). */
@Serializable
data class IranOverlayBackup(
    val rows: List<Row> = emptyList(),
    val switches: List<Switch> = emptyList(),
) {
    @Serializable
    data class Row(
        val family: String,
        val phraseId: String,
        val text: String,
        val action: String,
        val createdAt: Long = 0L,
        val outcome: String? = null,
    )

    @Serializable
    data class Switch(
        val family: String,
        val enabled: Boolean,
        val outcomeOverride: String? = null,
    )

    /**
     * Rows and switches as the repository takes them; unknown actions are kept (a newer app wrote them).
     * [IranOverlayBackupStore.restore] validates the rest.
     */
    fun toOverlay(): IranOverlay =
        IranOverlay(
            rows = rows.map { OverlayRow(it.family, it.phraseId, it.text, it.action, it.createdAt, it.outcome) },
            switches = switches.map { FamilySwitchRow(it.family, it.enabled, it.outcomeOverride) },
        )

    companion object {
        /** Rows and switches a restore accepts at most (a corrupt or hostile file cannot fill the table). */
        const val MAX_ENTRIES = 5000

        /** A section decoded row by row: bad rows are counted in [skipped], not fatal. */
        class Parsed(
            val backup: IranOverlayBackup,
            val skipped: Int,
        )

        /** @throws IllegalArgumentException when [element] is not an object. Rows past [MAX_ENTRIES] and undecodable rows are skipped. */
        fun parse(
            json: Json,
            element: JsonElement,
        ): Parsed {
            val obj = element as? JsonObject ?: throw IllegalArgumentException("iranOverlay is not an object")
            var skipped = 0

            fun <T> decodeAll(
                key: String,
                serializer: KSerializer<T>,
            ): List<T> {
                val array = obj[key] as? JsonArray
                if (obj[key] != null && array == null) skipped++
                val out = ArrayList<T>()
                for (item in array.orEmpty()) {
                    if (out.size >= MAX_ENTRIES) {
                        skipped++
                        continue
                    }
                    val row = runCatching { json.decodeFromJsonElement(serializer, item) }.getOrNull()
                    if (row == null) skipped++ else out += row
                }
                return out
            }
            return Parsed(IranOverlayBackup(decodeAll("rows", Row.serializer()), decodeAll("switches", Switch.serializer())), skipped)
        }

        fun of(overlay: IranOverlay) =
            IranOverlayBackup(
                overlay.rows.map { Row(it.family, it.phraseId, it.text, it.action, it.createdAt, it.outcome) },
                overlay.switches.map { Switch(it.family, it.enabled, it.outcomeOverride) },
            )
    }
}

/** What a restore did: [applied] rows and switches written, [skipped] ignored (not allowed by spec 5.1, invalid, over the cap). */
data class IranOverlayRestore(
    val applied: Int,
    val skipped: Int,
)

/** The slice of the overlay tables the settings backup reads and writes (an interface so tests can fake it). */
interface IranOverlayBackupStore {
    suspend fun export(): IranOverlayBackup

    /** Adds the file's acceptable rows and switches; rows with the same key are replaced, nothing is deleted. */
    suspend fun restore(backup: IranOverlayBackup): IranOverlayRestore
}

/**
 * Room-backed store. [pack] says which families exist (null = pack unavailable: nothing can be judged by family, the merge
 * enforces spec 5.1 later anyway). Edits spec 5.1 forbids (switching off or editing a protect class, outcomes not allowed) are
 * ignored and counted; added phrases are validated and re-keyed to their canonical id; unknown actions are kept.
 */
class RoomIranOverlayBackupStore(
    private val repository: IranOverlayRepository,
    private val pack: suspend () -> IranPack? = { null },
) : IranOverlayBackupStore {
    override suspend fun export() = IranOverlayBackup.of(repository.load())

    override suspend fun restore(backup: IranOverlayBackup): IranOverlayRestore {
        val p = pack()
        var skipped = 0
        val rows = ArrayList<OverlayRow>()
        for (r in backup.toOverlay().rows) {
            if (r.family.isBlank() || r.phraseId.isBlank()) {
                skipped++
                continue
            }
            val family = p?.family(r.family)
            if (OverlayPolicy.check(family, r) != null) {
                skipped++
                continue
            }
            if (r.action == OverlayRow.ACTION_ADD) {
                val text = OverlayPhrases.canonical(r.text)
                if (text == null) {
                    skipped++
                    continue
                }
                rows += r.copy(text = text, phraseId = OverlayPhrases.addedId(text), outcome = null)
            } else {
                rows += r
            }
        }
        val switches = ArrayList<FamilySwitchRow>()
        for (s in backup.toOverlay().switches) {
            val family = p?.family(s.family)
            val bad =
                s.family.isBlank() ||
                    (family != null && (!s.enabled && OverlayPolicy.switchCheck(family) != null)) ||
                    (
                        family != null && s.outcomeOverride != null &&
                            OverlayPolicy.outcomeCheck(family, PackOutcome.parse(s.outcomeOverride)) != null
                    )
            if (bad) skipped++ else switches += s
        }
        repository.restore(IranOverlay(rows, switches))
        return IranOverlayRestore(rows.size + switches.size, skipped)
    }
}
