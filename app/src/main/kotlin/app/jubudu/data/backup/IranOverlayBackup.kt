package app.jubudu.data.backup

import app.jubudu.data.iranrules.IranOverlayRepository
import app.jubudu.domain.iranrules.FamilySwitchRow
import app.jubudu.domain.iranrules.IranOverlay
import app.jubudu.domain.iranrules.OverlayRow
import kotlinx.serialization.Serializable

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

    fun toOverlay(): IranOverlay =
        IranOverlay(
            rows =
                rows
                    .filter { it.family.isNotBlank() && it.phraseId.isNotBlank() && it.action in KNOWN_ACTIONS }
                    .map { OverlayRow(it.family, it.phraseId, it.text, it.action, it.createdAt, it.outcome) },
            switches = switches.filter { it.family.isNotBlank() }.map { FamilySwitchRow(it.family, it.enabled, it.outcomeOverride) },
        )

    companion object {
        private val KNOWN_ACTIONS = setOf(OverlayRow.ACTION_ADD, OverlayRow.ACTION_DISABLE, OverlayRow.ACTION_OUTCOME)

        fun of(overlay: IranOverlay) =
            IranOverlayBackup(
                overlay.rows.map { Row(it.family, it.phraseId, it.text, it.action, it.createdAt, it.outcome) },
                overlay.switches.map { Switch(it.family, it.enabled, it.outcomeOverride) },
            )
    }
}

/** The slice of the overlay tables the settings backup reads and writes (an interface so tests can fake it). */
interface IranOverlayBackupStore {
    suspend fun export(): IranOverlayBackup

    /** Adds the file's rows and switches; rows with the same key are replaced, nothing is deleted. */
    suspend fun restore(backup: IranOverlayBackup): Int
}

class RoomIranOverlayBackupStore(
    private val repository: IranOverlayRepository,
) : IranOverlayBackupStore {
    override suspend fun export() = IranOverlayBackup.of(repository.load())

    override suspend fun restore(backup: IranOverlayBackup): Int {
        val overlay = backup.toOverlay()
        repository.restore(overlay)
        return overlay.rows.size + overlay.switches.size
    }
}
