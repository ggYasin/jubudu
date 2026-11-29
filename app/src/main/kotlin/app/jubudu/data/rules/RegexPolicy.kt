package app.jubudu.data.rules

/**
 * The rule-writing policy from `docs/regex-facts.md`, checked on a pattern's
 * SOURCE text: on Android `\d`, `\w`, `\s` and `\b` are Unicode-aware (they
 * differ from the JVM), `(?U)` is `UNICODE_CHARACTER_CLASS` (throws on
 * Android), an unbounded lookbehind throws, and `\p{IsArabic}` throws on API 26.
 * Rules are written with explicit classes instead.
 *
 * The check only reports; callers decide whether a finding is a warning
 * (user rules) or an error (bundled rules under `rules/iran/`, enforced by
 * the asset tests and `scripts/build_default_rules.py`).
 *
 * `scripts/regex_policy.py` implements the same algorithm; both are tested
 * against the shared table `scripts/regex_policy_cases.json`.
 */
object RegexPolicy {
    const val SHORTHAND = "shorthand"
    const val IS_ARABIC = "is_arabic"
    const val UNICODE_FLAG = "unicode_flag"
    const val UNBOUNDED_LOOKBEHIND = "unbounded_lookbehind"

    private val MESSAGES =
        mapOf(
            SHORTHAND to "uses \\d \\w \\s or \\b (Unicode-aware on Android, ASCII on the JVM); use an explicit class",
            IS_ARABIC to "uses \\p{IsArabic} or a variant (fails on Android 8); use \\p{InArabic} or a range",
            UNICODE_FLAG to "uses the (?U) flag (fails on Android); use explicit classes",
            UNBOUNDED_LOOKBEHIND to "has an unbounded lookbehind (fails on Android); bound it, e.g. {0,5}",
        )

    private val INLINE_FLAGS = Regex("""\(\?([a-zA-Z]*)(?:-[a-zA-Z]*)?[:)]""")
    private val OPEN_RANGE = Regex("""\{[0-9]+,\}""")

    /** Returns one short description per distinct policy violation in [pattern]. */
    fun violations(pattern: String): List<String> = codes(pattern).map { MESSAGES.getValue(it) }

    /** Violation codes in a fixed order (the shared test table uses these names). */
    fun codes(pattern: String): List<String> {
        val found = LinkedHashSet<String>()
        var classDepth = 0
        var i = 0
        while (i < pattern.length) {
            val c = pattern[i]
            if (c == '\\' && i + 1 < pattern.length) {
                val next = pattern[i + 1]
                when {
                    next == 'Q' -> {
                        val end = pattern.indexOf("\\E", i + 2)
                        i = if (end < 0) pattern.length else end + 2
                        continue
                    }

                    next in "dDwWsSbB" -> {
                        found += SHORTHAND
                    }

                    (next == 'p' || next == 'P') && pattern.getOrNull(i + 2) == '{' -> {
                        val close = pattern.indexOf('}', i + 3)
                        if (close > 0 && isArabicScriptName(pattern.substring(i + 3, close))) found += IS_ARABIC
                    }
                }
                i += 2
                continue
            }
            if (classDepth > 0) {
                if (c == '[') {
                    classDepth++
                } else if (c == ']') {
                    classDepth--
                }
                i++
                continue
            }
            when {
                c == '[' -> {
                    classDepth = 1
                    // A leading ] (after an optional ^) is a literal member.
                    var j = i + 1
                    if (pattern.getOrNull(j) == '^') j++
                    if (pattern.getOrNull(j) == ']') j++
                    i = j
                    continue
                }

                pattern.startsWith("(?<=", i) || pattern.startsWith("(?<!", i) -> {
                    if (isUnboundedLookbehind(pattern, i + 4)) found += UNBOUNDED_LOOKBEHIND
                }

                c == '(' && pattern.getOrNull(i + 1) == '?' -> {
                    val flags = INLINE_FLAGS.find(pattern, i)?.takeIf { it.range.first == i }
                    if (flags != null && 'U' in flags.groupValues[1]) found += UNICODE_FLAG
                }
            }
            i++
        }
        return ORDER.filter { it in found }
    }

    private val ORDER = listOf(SHORTHAND, IS_ARABIC, UNICODE_FLAG, UNBOUNDED_LOOKBEHIND)

    // The "Is" prefix is case-sensitive on the JVM, the script name is not.
    private fun isArabicScriptName(name: String): Boolean =
        name.startsWith("Is") && name.substring(2).lowercase() in setOf("arabic", "arab")

    /** Whether the group body starting at [start] (just after `(?<=`) has `*`, `+` or `{n,}`. */
    private fun isUnboundedLookbehind(
        pattern: String,
        start: Int,
    ): Boolean {
        var depth = 1
        var classDepth = 0
        var i = start
        while (i < pattern.length && depth > 0) {
            val c = pattern[i]
            when {
                c == '\\' -> {
                    if (pattern.startsWith("\\Q", i)) {
                        val end = pattern.indexOf("\\E", i + 2)
                        i = if (end < 0) pattern.length else end + 2
                    } else {
                        i += 2
                    }
                    continue
                }

                classDepth > 0 -> {
                    if (c == '[') {
                        classDepth++
                    } else if (c == ']') {
                        classDepth--
                    }
                }

                c == '[' -> {
                    classDepth = 1
                    var j = i + 1
                    if (pattern.getOrNull(j) == '^') j++
                    if (pattern.getOrNull(j) == ']') j++
                    i = j
                    continue
                }

                c == '(' -> {
                    depth++
                }

                c == ')' -> {
                    depth--
                }

                c == '*' -> {
                    return true
                }

                // A '+' right after '?' or '}' is a possessive marker, not a quantifier.
                c == '+' -> {
                    val prev = pattern.getOrNull(i - 1)
                    if (prev != '?' && prev != '}') return true
                }

                c == '{' && OPEN_RANGE.find(pattern, i)?.range?.first == i -> {
                    return true
                }
            }
            i++
        }
        return false
    }
}
