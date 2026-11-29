package app.jubudu.domain.iranrules

import java.util.regex.Pattern

/** A compiled phrase: the regex source and its longest literal piece (a pre-filter, spec 3.6). */
data class CompiledPhrase(
    val regex: String,
    val literal: String,
)

/**
 * The phrase compiler (rules-port-spec 1.2). It must produce exactly the regex string that
 * `scripts/build_iran_rules.py` (the reference compiler) writes into `pack.json`; a golden test
 * keeps the two from drifting.
 *
 * Tokens: a space = one or more whitespace chars; `~` = optional whitespace; `*` at the very
 * start / end = the word may continue on that side; `{n}` = a run of ASCII digits; `{gap}` = up
 * to 25 chars on one line, lazy; `^` / `$` at the very start / end = start / end of the message;
 * an ASCII letter = case-insensitive by a two-letter class; anything else is a literal.
 *
 * Regex policy (docs/regex-facts.md): explicit character classes, never `\d \w \b \s`, no inline
 * flags, no unbounded lookbehind; boundaries are one-char lookarounds over the letter class.
 */
object PhraseCompiler {
    /** The letter class used by the boundaries: Latin letters and the Persian/Arabic letter ranges. */
    const val LETTER_CLASS = "A-Za-zؠ-يٱ-ۓۺ-ۿ"
    private const val WS = "[ \\t\\n]"
    private const val REGEX_SPECIAL = "\\^$.|?*+()[]{}-"

    private enum class Kind { BOL, EOL, SPACE, OPT, NUM, GAP, LIT }

    private class Token(
        val kind: Kind,
        val text: Char = ' ',
    )

    fun isLetter(c: Char): Boolean {
        val code = c.code
        return c in 'a'..'z' || c in 'A'..'Z' || code in 0x0620..0x064A || code in 0x0671..0x06D3 || code in 0x06FA..0x06FF
    }

    private fun escape(c: Char): String =
        when {
            c in 'a'..'z' || c in 'A'..'Z' -> "[" + c.lowercaseChar() + c.uppercaseChar() + "]"
            REGEX_SPECIAL.indexOf(c) >= 0 -> "\\" + c
            else -> c.toString()
        }

    /** Compiles one phrase of the pack (not a `re:` line of cleanup.txt) or one brand name. */
    fun compile(phrase: String): CompiledPhrase {
        val starLeft = phrase.startsWith("*")
        var p = if (starLeft) phrase.substring(1) else phrase
        val starRight = p.endsWith("*")
        if (starRight) p = p.substring(0, p.length - 1)
        val tokens = ArrayList<Token>()
        var i = 0
        val n = p.length
        while (i < n) {
            val c = p[i]
            if (c == '^' && i == 0) {
                tokens.add(Token(Kind.BOL))
            } else if (c == '$' && i == n - 1) {
                tokens.add(Token(Kind.EOL))
            } else if (c == ' ') {
                while (i + 1 < n && p[i + 1] == ' ') i++
                tokens.add(Token(Kind.SPACE))
            } else if (c == '~') {
                tokens.add(Token(Kind.OPT))
            } else if (p.startsWith("{n}", i)) {
                tokens.add(Token(Kind.NUM))
                i += 2
            } else if (p.startsWith("{gap}", i)) {
                tokens.add(Token(Kind.GAP))
                i += 4
            } else {
                tokens.add(Token(Kind.LIT, c))
            }
            i++
        }
        val out = StringBuilder()
        if (p.isNotEmpty() && isLetter(p[0]) && !starLeft) out.append("(?<![").append(LETTER_CLASS).append("])")
        for (t in tokens) {
            when (t.kind) {
                Kind.BOL -> out.append('^').append(WS).append('*')
                Kind.EOL -> out.append(WS).append("*$")
                Kind.SPACE -> out.append(WS).append('+')
                Kind.OPT -> out.append(WS).append('*')
                Kind.NUM -> out.append("(?<![0-9])[0-9]+")
                Kind.GAP -> out.append("[^\\n]{0,25}?")
                Kind.LIT -> out.append(escape(t.text))
            }
        }
        if (p.isNotEmpty() && isLetter(p[p.length - 1]) && !starRight) out.append("(?![").append(LETTER_CLASS).append("])")
        var best = ""
        val cur = StringBuilder()
        for (t in tokens) {
            if (t.kind == Kind.LIT) {
                cur.append(t.text)
            } else {
                if (cur.length > best.length) best = cur.toString()
                cur.setLength(0)
            }
        }
        if (cur.length > best.length) best = cur.toString()
        return CompiledPhrase(out.toString(), best)
    }

    /** Compiles a regex source of the pack with the platform engine (JVM or ICU on Android). */
    fun toPattern(regex: String): Pattern = Pattern.compile(regex)
}
