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
import app.jubudu.domain.iranrules.OverlayPolicy
import app.jubudu.domain.iranrules.OverlayRow
import app.jubudu.domain.iranrules.PackFamily
import app.jubudu.domain.iranrules.PackOutcome
import app.jubudu.domain.iranrules.PhraseError
import app.jubudu.domain.iranrules.Rejection

/** A write the overlay does not accept (spec 5.1): [rejection] says why, [phraseError] details an invalid phrase. */
class IranOverlayRejected(
    val rejection: Rejection,
    val phraseError: PhraseError?,
) : IllegalArgumentException("Iranian overlay edit rejected: $rejection${phraseError?.let { " ($it)" }.orEmpty()}")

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

    /** Switches a shipped phrase off. [text] is the shipped text, kept for display. Not on protect classes. */
    suspend fun disablePhrase(
        family: PackFamily,
        phraseId: String,
        text: String,
    ) {
        reject(OverlayPolicy.check(family, OverlayRow(family.name, phraseId, text, OverlayRow.ACTION_DISABLE)))
        write { dao.upsertRows(listOf(RuleOverlayEntity(family.name, phraseId, text, OverlayRow.ACTION_DISABLE, clock()))) }
    }

    /** Removes every edit of one phrase (re-enables it, drops its outcome override, deletes an added phrase). Always allowed. */
    suspend fun restorePhrase(
        family: String,
        phraseId: String,
    ) = write { dao.deleteRow(family, phraseId) }

    /**
     * Adds a phrase of the user (allowed on every family that has a phrase list, protect classes included). Returns its id.
     * Adding the same text twice is one row.
     * @throws IranOverlayRejected when the phrase is not usable ([Rejection.INVALID_PHRASE]) or the class takes none.
     */
    suspend fun addPhrase(
        family: PackFamily,
        text: String,
        outcome: PackOutcome? = null,
    ): String {
        val v = OverlayPhrases.validate(text)
        val canonical = v.text ?: throw IranOverlayRejected(Rejection.INVALID_PHRASE, v.error)
        reject(OverlayPolicy.check(family, OverlayRow(family.name, "", canonical, OverlayRow.ACTION_ADD)))
        if (outcome != null) reject(OverlayPolicy.outcomeCheck(family, outcome))
        val id = OverlayPhrases.addedId(canonical)
        write { dao.upsertRows(listOf(RuleOverlayEntity(family.name, id, canonical, OverlayRow.ACTION_ADD, clock(), outcome?.name))) }
        return id
    }

    /** Gives a shipped phrase of a block family an outcome of its own ([text] = shipped text, for display). */
    suspend fun setPhraseOutcome(
        family: PackFamily,
        phraseId: String,
        text: String,
        outcome: PackOutcome,
    ) {
        reject(OverlayPolicy.check(family, OverlayRow(family.name, phraseId, text, OverlayRow.ACTION_OUTCOME, outcome = outcome.name)))
        write { dao.upsertRows(listOf(RuleOverlayEntity(family.name, phraseId, text, OverlayRow.ACTION_OUTCOME, clock(), outcome.name))) }
    }

    /** Switches a block family off or gives it an outcome. Protect classes and code lists cannot be switched. */
    suspend fun setFamilySwitch(
        family: PackFamily,
        enabled: Boolean,
        outcomeOverride: PackOutcome? = null,
    ) {
        reject(OverlayPolicy.switchCheck(family))
        if (outcomeOverride != null) reject(OverlayPolicy.outcomeCheck(family, outcomeOverride))
        write { dao.upsertSwitches(listOf(FamilySwitchEntity(family.name, enabled, outcomeOverride?.name))) }
    }

    /** Restores a family to the shipped state: no switch, no phrase edits. */
    suspend fun resetFamily(family: String) =
        write {
            dao.deleteSwitch(family)
            dao.deleteRowsOfFamily(family)
        }

    private fun reject(r: Rejection?) {
        if (r != null) throw IranOverlayRejected(r, null)
    }

    /**
     * Housekeeping after a merge (spec 5.3): deletes the edits of shipped phrases that vanished, adds the pack now ships itself
     * and switches of vanished families, and moves rows and switches of renamed families. The user's own ADD rows are never
     * passed here: callers give only the [DroppedOverlay.Reason.deletable] rows.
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
