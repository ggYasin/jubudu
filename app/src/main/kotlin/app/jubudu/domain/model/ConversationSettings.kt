package app.jubudu.domain.model

import app.jubudu.domain.iranrules.ConversationSwitches
import app.jubudu.domain.iranrules.IranLevel
import app.jubudu.domain.iranrules.SpamOverride

/**
 * The per-conversation switches the owner sets from the conversation menu (F24). "Never spam" and "always spam" exclude each
 * other: turning one on turns the other off.
 */
data class ConversationSettings(
    val neverSpam: Boolean = false,
    val alwaysSpam: Boolean = false,
    val neverCode: Boolean = false,
    val usesCompany: Boolean = false,
    /** Future per-conversation strictness (F25): `STRICT` or `LENIENT`; null is normal. Not shown in the UI. */
    val strictness: String? = null,
) {
    val isDefault: Boolean get() = this == NONE

    fun withNeverSpam(on: Boolean) = copy(neverSpam = on, alwaysSpam = if (on) false else alwaysSpam)

    fun withAlwaysSpam(on: Boolean) = copy(alwaysSpam = on, neverSpam = if (on) false else neverSpam)

    /** What the categorizer's Iranian stage reads; the "never spam" switch wins if a corrupt row has both. */
    fun toSwitches(): ConversationSwitches =
        ConversationSwitches(
            spamOverride =
                when {
                    neverSpam -> SpamOverride.NEVER
                    alwaysSpam -> SpamOverride.ALWAYS
                    else -> SpamOverride.NONE
                },
            level = IranLevel.entries.firstOrNull { it.name == strictness } ?: IranLevel.NORMAL,
        )

    companion object {
        val NONE = ConversationSettings()
    }
}
