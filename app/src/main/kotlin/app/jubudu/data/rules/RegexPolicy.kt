package app.jubudu.data.rules

/**
 * The rule-writing policy from `docs/regex-facts.md`, checked on a pattern's
 * SOURCE text: on Android `\d`, `\w`, `\s` and `\b` are Unicode-aware (they
 * differ from the JVM), an unbounded lookbehind throws, and `\p{IsArabic}`
 * throws on API 26. Rules are written with explicit classes instead.
 *
 * The check only reports; callers decide whether a finding is a warning
 * (user rules) or an error (bundled rules under `rules/iran/`, enforced by
 * the asset tests and `scripts/build_default_rules.py`).
 */
object RegexPolicy {
    /** Returns one short description per distinct policy violation in [pattern]. */
    fun violations(pattern: String): List<String> {
        val found = LinkedHashSet<String>()
        var inClass = false
        var i = 0
        while (i < pattern.length) {
            val c = pattern[i]
            when {
                c == '\\' && i + 1 < pattern.length -> {
                    val next = pattern[i + 1]
                    if (next in "dDwWsSbB") {
                        found += "uses \\$next (Unicode-aware on Android, ASCII on the JVM); use an explicit class"
                    } else if ((next == 'p' || next == 'P') && pattern.startsWith("{IsArabic}", i + 2)) {
                        found += "uses \\p{IsArabic} (fails on Android 8); use \\p{InArabic} or a range"
                    }
                    i += 2
                    continue
                }

                c == '[' -> {
                    inClass = true
                }

                c == ']' -> {
                    inClass = false
                }

                !inClass && (pattern.startsWith("(?<=", i) || pattern.startsWith("(?<!", i)) -> {
                    if (isUnboundedLookbehind(pattern, i + 4)) {
                        found += "has an unbounded lookbehind (fails on Android); bound it, e.g. {0,5}"
                    }
                }
            }
            i++
        }
        return found.toList()
    }

    /** Whether the group body starting at [start] (just after `(?<=`) has `*`, `+` or `{n,}`. */
    private fun isUnboundedLookbehind(
        pattern: String,
        start: Int,
    ): Boolean {
        var depth = 1
        var inClass = false
        var i = start
        while (i < pattern.length && depth > 0) {
            val c = pattern[i]
            when {
                c == '\\' -> {
                    i += 2
                    continue
                }

                inClass -> {
                    if (c == ']') inClass = false
                }

                c == '[' -> {
                    inClass = true
                }

                c == '(' -> {
                    depth++
                }

                c == ')' -> {
                    depth--
                }

                c == '*' || c == '+' -> {
                    return true
                }

                c == '{' && OPEN_RANGE.find(pattern, i)?.range?.first == i -> {
                    return true
                }
            }
            i++
        }
        return false
    }

    private val OPEN_RANGE = Regex("""\{[0-9]+,\}""")
}
