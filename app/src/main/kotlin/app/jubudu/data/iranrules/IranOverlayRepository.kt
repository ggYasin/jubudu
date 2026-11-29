package app.jubudu.data.iranrules

import androidx.room.withTransaction
import app.jubudu.data.db.FamilySwitchEntity
import app.jubudu.data.db.JubuduDatabase
import app.jubudu.data.db.RuleOverlayEntity
import app.jubudu.data.rules.RulesRevision
import app.jubudu.domain.iranrules.DroppedOverlay
import app.jubudu.domain.iranrules.FamilySwitchRow
import app.jubudu.domain.iranrules.IranOverlay
import app.jubudu.domain.iranrules.OverlayPhrases
import app.jubudu.domain.iranrules.OverlayRow
import app.jubudu.domain.iranrules.PackOutcome

/**
 * The user's edits of the Iranian pack (rules-port-spec 5.3): reads and writes `rule_overlay` and `family_switch`.
 * Every write bumps [rulesRevision] after it commits, so [IranPackLoader] rebuilds its snapshot for the next message.
 */
class IranOverlayRepository(
    private val database: JubuduDatabase,
    val rulesRevision: RulesRevision,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val dao get() = database.iranOverlayDao()

    suspend fun load(): IranOverlay = IranOverlay(dao.allRows().map { it.toRow() }, dao.allSwitches().map { it.toRow() })

    /** Switches a shipped phrase off. [text] is the shipped text, kept for display. */
    suspend fun disablePhrase(
        family: String,
        phraseId: String,
        text: String,
    ) = write { dao.upsertRows(listOf(RuleOverlayEntity(family, phraseId, text, OverlayRow.ACTION_DISABLE, clock()))) }

    /** Removes every edit of one phrase (re-enables it, drops its outcome override, deletes an added phrase). */
    suspend fun restorePhrase(
        family: String,
        phraseId: String,
    ) = write { dao.deleteRow(family, phraseId) }

    /** Adds a phrase of the user. Returns its id, or null when [text] is not a usable phrase. Adding the same text twice is one row. */
    suspend fun addPhrase(
        family: String,
        text: String,
        outcome: PackOutcome? = null,
    ): String? {
        val canonical = OverlayPhrases.canonical(text) ?: return null
        val id = OverlayPhrases.addedId(canonical)
        write { dao.upsertRows(listOf(RuleOverlayEntity(family, id, canonical, OverlayRow.ACTION_ADD, clock(), outcome?.name))) }
        return id
    }

    /** Gives a shipped phrase an outcome of its own ([text] = shipped text, for display). */
    suspend fun setPhraseOutcome(
        family: String,
        phraseId: String,
        text: String,
        outcome: PackOutcome,
    ) = write { dao.upsertRows(listOf(RuleOverlayEntity(family, phraseId, text, OverlayRow.ACTION_OUTCOME, clock(), outcome.name))) }

    suspend fun setFamilySwitch(
        family: String,
        enabled: Boolean,
        outcomeOverride: PackOutcome? = null,
    ) = write { dao.upsertSwitches(listOf(FamilySwitchEntity(family, enabled, outcomeOverride?.name))) }

    /** Restores a family to the shipped state: no switch, no phrase edits. */
    suspend fun resetFamily(family: String) =
        write {
            dao.deleteSwitch(family)
            dao.deleteRowsOfFamily(family)
        }

    /**
     * Housekeeping after a merge (spec 5.3): deletes the rows [report] says no longer have a target, and moves rows and
     * switches of renamed families. Rows that merely could not be applied (invalid text) are deleted too.
     */
    suspend fun reconcile(
        dropped: List<DroppedOverlay>,
        droppedSwitches: List<String>,
        renamed: Map<String, String>,
    ) {
        if (dropped.isEmpty() && droppedSwitches.isEmpty() && renamed.isEmpty()) return
        // No revision bump: dropped rows had no effect on the snapshot, and a renamed family's rows were already applied by the merge.
        write(bump = false) {
            for ((old, new) in renamed) {
                val rows = dao.allRows().filter { it.family == old }
                dao.deleteRowsOfFamily(old)
                dao.upsertRows(rows.map { it.copy(family = new) })
                dao.allSwitches().firstOrNull { it.family == old }?.let {
                    dao.deleteSwitch(old)
                    dao.upsertSwitches(listOf(it.copy(family = new)))
                }
            }
            for (d in dropped) dao.deleteRow(d.family, d.phraseId)
            for (s in droppedSwitches) dao.deleteSwitch(s)
        }
    }

    /** Backup restore: adds the file's rows and switches, replacing those with the same key (merge, never delete). */
    suspend fun restore(overlay: IranOverlay) {
        if (overlay.rows.isEmpty() && overlay.switches.isEmpty()) return
        write {
            dao.upsertRows(overlay.rows.map { it.toEntity() })
            dao.upsertSwitches(overlay.switches.map { it.toEntity() })
        }
    }

    private suspend fun write(
        bump: Boolean = true,
        block: suspend () -> Unit,
    ) {
        database.withTransaction { block() }
        if (bump) rulesRevision.bump()
    }
}

internal fun RuleOverlayEntity.toRow() = OverlayRow(family, phraseId, text, action, createdAt, outcome)

internal fun OverlayRow.toEntity() = RuleOverlayEntity(family, phraseId, text, action, createdAt, outcome)

internal fun FamilySwitchEntity.toRow() = FamilySwitchRow(family, enabled, outcomeOverride)

internal fun FamilySwitchRow.toEntity() = FamilySwitchEntity(family, enabled, outcomeOverride)
