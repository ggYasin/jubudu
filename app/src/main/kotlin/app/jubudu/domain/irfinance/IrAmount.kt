package app.jubudu.domain.irfinance

import app.jubudu.domain.calendar.ShamsiText

/** Unit words of an Iranian amount (finance-port-spec 2.3). */
enum class IrUnit(
    /** Multiplier to Rial. */
    val toRial: Long,
) {
    RIAL(1),
    TOMAN(10),
    THOUSAND_RIAL(1_000),
    THOUSAND_TOMAN(10_000),
}

/** A parsed amount with its sign as written; [rial] is always positive. */
data class IrSignedAmount(
    val rial: Long,
    val negative: Boolean,
)

/**
 * Iranian amounts as the banks write them (finance-port-spec 2.3). Pure functions; never uses the host `AmountParser`,
 * because here a `.` is ALWAYS a group separator (Rial has no fraction: `101.010` is 101010).
 */
object IrAmount {
    /** Plausibility bound: more than this many Rial is rejected. */
    const val MAX_RIAL: Long = 100_000_000_000_000L

    private val GROUP_SEPARATORS = setOf(',', '.', '،')

    /** The unit named by [word] (finance text, trimmed), or null when it is not a unit word. */
    fun unitOf(word: String?): IrUnit? =
        when (word?.trim()) {
            "ریال" -> IrUnit.RIAL
            "تومان" -> IrUnit.TOMAN
            "هزار ریال" -> IrUnit.THOUSAND_RIAL
            "هزار تومان" -> IrUnit.THOUSAND_TOMAN
            else -> null
        }

    /**
     * The value of a captured amount in Rial, or null when the capture is rejected: digits only, or groups of exactly
     * three digits after a first group of one to three digits, all separated by the SAME separator character; a value of
     * zero or above [MAX_RIAL] after the unit is applied is rejected. Persian and Arabic-Indic digits are accepted.
     */
    fun parse(
        raw: String,
        unit: IrUnit = IrUnit.RIAL,
    ): Long? {
        val magnitude = magnitude(raw) ?: return null
        if (magnitude <= 0L || magnitude > MAX_RIAL / unit.toRial) return null
        return magnitude * unit.toRial
    }

    /**
     * An amount with an optional sign before or after (`-2,468`, `2,468-`, `+1,000`); exactly one sign at most.
     * Returns null for a rejected capture or two signs.
     */
    fun parseSigned(
        raw: String,
        unit: IrUnit = IrUnit.RIAL,
    ): IrSignedAmount? {
        val text = raw.trim()
        val lead = text.firstOrNull()?.takeIf { it == '-' || it == '+' }
        val trail = text.lastOrNull()?.takeIf { (it == '-' || it == '+') && text.length > 1 }
        if (lead != null && trail != null) return null
        val sign = lead ?: trail
        val body =
            when {
                lead != null -> text.drop(1)
                trail != null -> text.dropLast(1)
                else -> text
            }
        val rial = parse(body, unit) ?: return null
        return IrSignedAmount(rial, negative = sign == '-')
    }

    /**
     * A balance: like [parseSigned] but zero is allowed (an empty account), and a minus on either side makes it negative
     * (an overdraft). Returns the signed Rial value, or null when rejected.
     */
    fun parseBalance(
        raw: String,
        unit: IrUnit = IrUnit.RIAL,
    ): Long? {
        val text = raw.trim()
        val negative = text.startsWith("-") || text.endsWith("-")
        val body = text.removePrefix("-").removeSuffix("-")
        val magnitude = magnitude(body) ?: return null
        if (magnitude > MAX_RIAL / unit.toRial) return null
        val rial = magnitude * unit.toRial
        return if (negative) -rial else rial
    }

    /** The integer value of a grouped or plain digit string, or null (no overflow: at most 15 digits). */
    private fun magnitude(raw: String): Long? {
        val text = ShamsiText.toAsciiDigits(raw.trim())
        if (text.isEmpty() || text.length > 24) return null
        if (text.all { it in '0'..'9' }) return text.takeIf { it.length <= 15 }?.toLong()
        val separator = text.firstOrNull { !it.isDigit() } ?: return null
        if (separator !in GROUP_SEPARATORS) return null
        val groups = text.split(separator)
        if (groups.size < 2) return null
        if (groups.first().length !in 1..3 || groups.drop(1).any { it.length != 3 }) return null
        if (groups.any { g -> !g.all { it in '0'..'9' } }) return null
        val digits = groups.joinToString("")
        return digits.takeIf { it.length <= 15 }?.toLong()
    }

    /** Formats Rial with `,` groups (for tests and fixtures): the inverse of [parse] for the grouped grammar. */
    fun groupedText(
        rial: Long,
        separator: Char = ',',
    ): String {
        val digits = rial.toString()
        val groups = digits.reversed().chunked(3)
        return groups.joinToString(separator.toString()).reversed()
    }
}
