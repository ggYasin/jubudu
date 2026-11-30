package app.jubudu.domain.irfinance

import app.jubudu.domain.calendar.ShamsiText

/**
 * An Iranian bank account or masked card as the app keys it (finance-port-spec 2.4).
 *
 * The [key] is the bank key, a colon and the [part]: the account digits with every non-digit removed (dots dropped;
 * an IBAN is `IR` plus its digits), or for a masked card the digits on both sides joined with one `*`. NEVER the last
 * four digits alone: two accounts of one bank can share them. A message without any account uses [main].
 */
data class IrAccount(
    val bank: String,
    val part: String,
) {
    val key: String get() = "$bank:$part"

    /** True for a masked card (`000000*0000`). */
    val isMasked: Boolean get() = '*' in part

    /** The last four digits shown to the user (`••0000`); empty for the bank-wide `main` account. */
    val tail: String get() = part.filter { it in '0'..'9' }.takeLast(4)

    companion object {
        const val MAIN = "main"

        /** The one account of a bank whose messages name none. */
        fun main(bank: String): IrAccount = IrAccount(bank, MAIN)

        /** The account named by [raw] (as captured: digits, dots, stars, direction marks), or null when it has no digit. */
        fun of(
            bank: String,
            raw: String?,
        ): IrAccount? {
            val text = ShamsiText.toAsciiDigits(raw.orEmpty()).filterNot { it in MARKS }.trim()
            if (text.none { it in '0'..'9' }) return null
            if ('*' in text) {
                val left = text.substringBefore('*').filter { it in '0'..'9' }
                val right = text.substringAfterLast('*').filter { it in '0'..'9' }
                // A bank that prints only the tail (`****12345`) or only the head: the key is the printed digits (spec 2.4).
                val printed = left + right
                if (printed.isEmpty()) return null
                return IrAccount(bank, if (left.isEmpty() || right.isEmpty()) printed else "$left*$right")
            }
            val digits = text.filter { it in '0'..'9' }
            val iban = text.startsWith("IR", ignoreCase = true)
            return IrAccount(bank, if (iban) "IR$digits" else digits)
        }

        private val MARKS = setOf('‎', '‏', '‪', '‫', '‬', '‭', '‮', '⁦', '⁧', '⁨', '⁩', ' ')
    }
}
