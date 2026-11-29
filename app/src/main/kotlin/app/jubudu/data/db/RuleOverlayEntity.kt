package app.jubudu.data.db

import androidx.room.Entity

/**
 * A user edit of an Iranian pack entry (rules-port-spec 5.3): `ADD` (a phrase of the user; [phraseId] is derived from its text),
 * `DISABLE` (a shipped phrase switched off; [text] is its text at the time, for display) or `OUTCOME` (a shipped phrase or an
 * added phrase with an outcome of its own in [outcome]). Keyed by family name and phrase id so edits survive pack updates.
 */
@Entity(tableName = "rule_overlay", primaryKeys = ["family", "phraseId"])
data class RuleOverlayEntity(
    val family: String,
    val phraseId: String,
    val text: String,
    val action: String,
    val createdAt: Long,
    val outcome: String? = null,
)

/** A per-family switch of the Iranian pack: the family enabled or not, and an optional outcome override (SPAM / PROMO / OK). */
@Entity(tableName = "family_switch")
data class FamilySwitchEntity(
    @androidx.room.PrimaryKey val family: String,
    val enabled: Boolean,
    val outcomeOverride: String? = null,
)
