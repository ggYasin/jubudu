package app.jubudu.domain.iranrules

import app.jubudu.domain.text.PersianText
import java.util.regex.Matcher
import java.util.regex.Pattern

/**
 * The verification-code pipeline of the Iranian pack (rules-port-spec 2.3, with the lead decisions of section 9).
 * Order: override, rule text, cleanup, context, keyword occurrences (qualifiers, weak keyword, [findAfter]),
 * code-before-keyword form, English "NNN NNN to verify", bare bank form; every found value goes through the
 * positional veto. All lists come from the parsed [IranPackAsset] (the `codes/` families); nothing is hard-coded
 * except the structural rules that `rules/iran/pack/codes/rules.md` describes in words.
 *
 * The instance is immutable and thread-safe; [extract] allocates only per-call state.
 */
class IranCodeExtractor(
    asset: IranPackAsset,
) : CodeExtractor {
    private class Entry(
        val text: String,
        val pattern: Pattern,
        val section: Map<String, String>,
    )

    private class Veto(
        val file: String,
        val reach: Int,
        val patterns: List<Pattern>,
    )

    private fun family(
        asset: IranPackAsset,
        name: String,
    ): IranFamily = asset.families.firstOrNull { it.file == "codes/$name.txt" } ?: error("pack has no codes/$name.txt")

    private fun entries(f: IranFamily) = f.phrases.map { Entry(it.text, Pattern.compile(it.regex), it.section) }

    private val cleanup = entries(family(asset, "cleanup")).map { it.pattern }
    private val context = entries(family(asset, "context")).map { it.pattern }
    private val keywordFamily = family(asset, "keywords")
    private val weakKeyword: String? = keywordFamily.header["weak"]
    private val lettersOnlyLabel = keywordFamily.header["letters_only"] == "label"
    private val keywords = entries(keywordFamily)
    private val keywordsAfter = entries(family(asset, "keywords-after")).map { it.pattern }
    private val nonSecret = entries(family(asset, "qualifier-nonsecret")).map { it.pattern }
    private val handover = entries(family(asset, "qualifier-handover")).map { it.pattern }
    private val rejectAfter = entries(family(asset, "reject-after")).map { it.pattern }
    private val rejectBefore = entries(family(asset, "reject-before")).map { it.pattern }
    private val skipWords: Set<String>
    private val maxUnknown: Int
    private val maxUnknownBeforeColon: Int
    private val maxUnknownWithContext: Int
    private val window: Int
    private val vetoes: List<Veto>
    private val withPatterns: Map<String, Pattern>

    init {
        val skip = family(asset, "skip")
        skipWords = skip.phrases.map { it.text.lowercase() }.toSet()
        maxUnknown = skip.header["max_unknown_words"]?.toInt() ?: 3
        maxUnknownBeforeColon = skip.header["max_unknown_words_before_colon"]?.toInt() ?: 8
        maxUnknownWithContext = skip.header["max_unknown_words_with_context"]?.toInt() ?: 6
        window = skip.header["window"]?.toInt() ?: 70
        vetoes =
            asset.families.filter { it.kind == "veto" && it.file.startsWith("codes/") }.map { f ->
                val reach = f.header["reach"]
                val limit = if (reach == "any") Int.MAX_VALUE else reach?.toInt() ?: DEFAULT_VETO_REACH
                Veto(f.name, limit, f.phrases.map { Pattern.compile(it.regex) })
            }
        withPatterns =
            keywords.mapNotNull { it.section["with"] }.distinct().associateWith { Pattern.compile(PhraseCompiler.compile(it).regex) }
    }

    override fun extract(
        body: String,
        sender: String?,
        flags: CodeFlags,
    ): CodeResult {
        if (flags.neverRetrieveCodes) return CodeResult.None(NoCodeReason.OVERRIDE)
        val norm = PersianText.normalize(body.take(RuleText.MAX_LENGTH))
        val t = RuleText.fold(norm.text)
        if (t.isBlank()) return CodeResult.None(NoCodeReason.EMPTY_TEXT)
        return Run(norm, t).go()
    }

    /** A candidate token or keyword occurrence: [start, end) in the cleaned text. */
    private class Span(
        val start: Int,
        val end: Int,
        val entry: Entry? = null,
    ) {
        val length get() = end - start
    }

    private class Found(
        val value: String,
        val start: Int,
        val end: Int,
        val kind: CodeKind,
        val step: CodeStep,
    )

    private inner class Run(
        val norm: PersianText.Normalized,
        val t: String,
    ) {
        val c: String
        private val toT: IntArray // index in the cleaned text -> index in the rule text
        private var firstReject: NoCodeReason? = null
        private lateinit var activeKeywords: List<Span>
        private lateinit var contextInC: List<Span>
        private lateinit var tokens: List<Span>

        init {
            var text = t
            var map = IntArray(t.length) { it }
            for (p in cleanup) {
                val m = p.matcher(text)
                if (!m.find()) continue
                val sb = StringBuilder(text.length)
                val nm = IntArray(text.length)
                var n = 0
                var last = 0
                do {
                    for (i in last until m.start()) {
                        sb.append(text[i])
                        nm[n++] = map[i]
                    }
                    sb.append(' ')
                    nm[n++] = map[m.start()]
                    last = m.end()
                } while (m.find())
                for (i in last until text.length) {
                    sb.append(text[i])
                    nm[n++] = map[i]
                }
                text = sb.toString()
                map = nm.copyOf(n)
            }
            c = text
            toT = map
        }

        fun go(): CodeResult {
            val hasContext = context.any { it.matcher(t).find() }
            val activeAll =
                keywords.filter { k ->
                    val w = k.section["with"]
                    w == null || withPatterns.getValue(w).matcher(c).find()
                }
            val order = compareBy<Span> { it.start }.thenByDescending { it.length }
            activeKeywords = spans(activeAll.map { it.pattern to it }).sortedWith(order)
            contextInC = spans(context.map { it to null })
            tokens = tokenize()
            var sawQualifier = false
            var sawWeakWithoutContext = false
            for (km in activeKeywords) {
                val qualifier = qualifierAfter(km.end)
                if (qualifier != null) {
                    if (qualifier.first) {
                        sawQualifier = true
                        continue
                    }
                    val x = findAfter(qualifier.second)
                    if (x != null) return finish(Found(x.value, x.start, x.end, CodeKind.HANDOVER, CodeStep.HANDOVER_QUALIFIER), false)
                    continue
                }
                var step = CodeStep.KEYWORD_THEN_CODE
                if (km.entry!!.text == weakKeyword && !hasContext) {
                    if (!labelForm(km)) {
                        sawWeakWithoutContext = true
                        continue
                    }
                    step = CodeStep.LABEL_FORM
                }
                val x = findAfter(km.end)
                if (x != null) return finish(Found(x.value, x.start, x.end, CodeKind.CODE, step))
            }
            if (hasContext) {
                codeBeforeKeyword()?.let { return it }
                englishVerify()?.let { return it }
            }
            bareBank()?.let { return it }
            val reason =
                firstReject ?: when {
                    sawQualifier -> NoCodeReason.NON_SECRET_QUALIFIER
                    sawWeakWithoutContext -> NoCodeReason.WEAK_KEYWORD_WITHOUT_CONTEXT
                    activeKeywords.isEmpty() -> NoCodeReason.NO_KEYWORD
                    else -> NoCodeReason.NO_CANDIDATE
                }
            return CodeResult.None(reason)
        }

        private fun spans(list: List<Pair<Pattern, Entry?>>): List<Span> {
            val out = ArrayList<Span>()
            for ((p, e) in list) {
                val m = p.matcher(c)
                while (m.find()) out.add(Span(m.start(), m.end(), e))
            }
            return out
        }

        private fun tokenize(): List<Span> {
            val out = ArrayList<Span>()
            val m = TOKEN.matcher(c)
            while (m.find()) if (m.end() - m.start() >= MIN_TOKEN) out.add(Span(m.start(), m.end()))
            return out
        }

        private fun matcherAt(
            p: Pattern,
            from: Int,
            to: Int = c.length,
        ): Matcher =
            p
                .matcher(c)
                .region(from, to)
                .useTransparentBounds(true)
                .useAnchoringBounds(false)

        /** Pair(isNonSecret, end of the qualifier) of the first qualifier right after [end]; hand-over wins over non-secret (as the lab). */
        private fun qualifierAfter(end: Int): Pair<Boolean, Int>? {
            for (p in handover) {
                val m = matcherAt(p, end)
                if (m.lookingAt()) return false to m.end()
            }
            for (p in nonSecret) if (matcherAt(p, end).lookingAt()) return true to end
            return null
        }

        /** Label form of the weak keyword: only `*<>#` and spaces before it, at most 3 words and ':' after it. */
        private fun labelForm(km: Span): Boolean {
            for (i in 0 until km.start) {
                val ch = c[i]
                if (!(ch == ' ' || ch == '\t' || ch == '\n' || ch == '*' || ch == '<' || ch == '>' || ch == '#')) return false
            }
            val m = matcherAt(LABEL, km.end)
            if (!m.lookingAt()) return false
            val words = c.substring(km.end, m.end() - 1).split(WS).count { it.isNotEmpty() }
            return words <= LABEL_MAX_WORDS
        }

        private fun note(reason: NoCodeReason?) {
            if (reason == null) return
            val first = firstReject
            if (first == null || (first == NoCodeReason.BAD_SHAPE && reason != NoCodeReason.BAD_SHAPE)) firstReject = reason
        }

        /** The first acceptable candidate after [start] (the spec's `findAfter`), or null. */
        private fun findAfter(start: Int): Found? {
            var idx = firstTokenFrom(start)
            while (idx < tokens.size) {
                val tok = tokens[idx++]
                if (tok.start > start + window) return null
                if (keywordInGap(start, tok.start)) return null
                val gap = c.substring(start, tok.start)
                val gapTrim = gap.trimEnd()
                val colonEnd = gapTrim.endsWith(":")
                val unknown = gap.replace(PUNCT, " ").split(WS).count { it.isNotEmpty() && it.lowercase() !in skipWords }
                var limit = if (colonEnd) maxUnknownBeforeColon else maxUnknown
                if (contextInGap(start, tok.start)) limit = maxOf(limit, maxUnknownWithContext)
                if (unknown > limit) return null
                val strict = unknown == 0 || colonEnd
                val reject = candidateReject(tok, strict)
                if (reject == null) return Found(tok.text().replace("-", ""), tok.start, tok.end, CodeKind.CODE, CodeStep.KEYWORD_THEN_CODE)
                note(reject)
            }
            return if (lettersOnlyLabel) findLettersOnly(start) else null
        }

        /**
         * Second pass (the lab's `find_after`): only when no digit code was found. The first token without a digit
         * decides: not a letters-only code ends the search; a letters-only code counts when the gap ends with ':' or it
         * is the last token. Same window, keyword-in-gap and unknown-word limits as the digit scan.
         */
        private fun findLettersOnly(start: Int): Found? {
            var idx = firstTokenFrom(start)
            while (idx < tokens.size) {
                val tok = tokens[idx++]
                if (tok.start > start + window) return null
                if (keywordInGap(start, tok.start)) return null
                val gap = c.substring(start, tok.start)
                val colonEnd = gap.trimEnd().endsWith(":")
                val unknown = gap.replace(PUNCT, " ").split(WS).count { it.isNotEmpty() && it.lowercase() !in skipWords }
                var limit = if (colonEnd) maxUnknownBeforeColon else maxUnknown
                if (contextInGap(start, tok.start)) limit = maxOf(limit, maxUnknownWithContext)
                if (unknown > limit) return null
                if (tok.text().any { it in '0'..'9' }) continue
                if (!isLettersOnlyCode(tok)) return null
                return if (colonEnd || isLastToken(tok)) {
                    Found(tok.text(), tok.start, tok.end, CodeKind.CODE, CodeStep.KEYWORD_THEN_CODE)
                } else {
                    null
                }
            }
            return null
        }

        private fun Span.text() = c.substring(start, end)

        /** Nothing but spaces and punctuation after the token: it is the last token of the message. */
        private fun isLastToken(tok: Span): Boolean {
            for (i in tok.end until c.length) if (Character.isLetterOrDigit(c[i])) return false
            return true
        }

        private fun isLettersOnlyCode(tok: Span): Boolean {
            val s = tok.text()
            if (!LETTERS_ONLY.matcher(s).matches()) return false
            if (tok.start > 0 && c[tok.start - 1] in "=/?&.@") return false
            return true
        }

        private fun firstTokenFrom(pos: Int): Int {
            var lo = 0
            var hi = tokens.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (tokens[mid].start < pos) lo = mid + 1 else hi = mid
            }
            return lo
        }

        private fun keywordInGap(
            from: Int,
            to: Int,
        ): Boolean {
            var lo = 0
            var hi = activeKeywords.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (activeKeywords[mid].start < from) lo = mid + 1 else hi = mid
            }
            var i = lo
            while (i < activeKeywords.size && activeKeywords[i].start < to) {
                if (activeKeywords[i].end <= to) return true
                i++
            }
            return false
        }

        private fun contextInGap(
            from: Int,
            to: Int,
        ): Boolean = contextInC.any { it.start >= from && it.end <= to }

        /** Null when [tok] is acceptable, otherwise the reason it is not. */
        private fun candidateReject(
            tok: Span,
            strict: Boolean,
        ): NoCodeReason? {
            val raw = tok.text()
            val v = raw.replace("-", "")
            val digits = v.count { it in '0'..'9' }
            if (digits == 0) return NoCodeReason.BAD_SHAPE
            if (PHONE.matcher(v).matches() || LANDLINE.matcher(v).matches()) return NoCodeReason.PHONE_LIKE
            val before = if (tok.start > 0) c[tok.start - 1] else ' '
            val after = if (tok.end < c.length) c[tok.end] else ' '
            if (before == '*' || before == '#' || after == '*' || after == '#') return NoCodeReason.STAR_OR_HASH
            if (maskedCard(tok)) return NoCodeReason.CARD_FRAGMENT
            if (digitBeside(tok.start - 2, before) || digitBeside(tok.end + 1, after)) {
                val dateLike = before == ':' || after == ':' || before == '/' || after == '/'
                return if (dateLike) NoCodeReason.DATE_OR_TIME else NoCodeReason.AMOUNT_LIKE
            }
            if (DATE_HYPHEN.matcher(raw).matches()) return NoCodeReason.DATE_OR_TIME
            if (before == '@' || after == '@') return NoCodeReason.GLUED_TO_ADDRESS
            if (before == '.' && tok.start >= 2 && Character.isLetterOrDigit(c[tok.start - 2])) return NoCodeReason.GLUED_TO_ADDRESS
            if (after == '.' && tok.end + 1 < c.length &&
                (c[tok.end + 1] in 'a'..'z' || c[tok.end + 1] in 'A'..'Z')
            ) {
                return NoCodeReason.GLUED_TO_ADDRESS
            }
            for (p in rejectAfter) if (matcherAt(p, tok.end).lookingAt()) return NoCodeReason.AMOUNT_LIKE
            if (precededByRejectBefore(tok.start)) return NoCodeReason.CARD_FRAGMENT
            if (digits == v.length) {
                if (v.length > MAX_DIGITS_ONLY) return NoCodeReason.LONG_DIGIT_RUN
                if (v.length < MIN_LENGTH) return NoCodeReason.BAD_SHAPE
            } else {
                if (v.length !in MIN_LENGTH..MAX_MIXED || digits < 2 || !strict) return NoCodeReason.BAD_SHAPE
            }
            return null
        }

        /** A separator char [sep] next to the token and a digit beyond it ([beyond] is that digit's index). */
        private fun digitBeside(
            beyond: Int,
            sep: Char,
        ): Boolean {
            if (sep != '/' && sep != ':' && sep != ',' && sep != '.') return false
            return beyond in c.indices && c[beyond] in '0'..'9'
        }

        private fun maskedCard(tok: Span): Boolean {
            val pre = tok.start >= 2 && c[tok.start - 2] == '*' && c[tok.start - 1] == '-'
            val post = tok.end + 1 < c.length && c[tok.end] == '-' && c[tok.end + 1] == '*'
            return pre || post
        }

        private fun precededByRejectBefore(start: Int): Boolean {
            var i = start
            while (i > 0 && (c[i - 1] == ' ' || c[i - 1] == '\t' || c[i - 1] == '\n')) i--
            if (i > 0 && c[i - 1] in "([{<«") i--
            while (i > 0 && (c[i - 1] == ' ' || c[i - 1] == '\t' || c[i - 1] == '\n')) i--
            if (i == 0) return false
            val from = maxOf(0, i - 40)
            for (p in rejectBefore) {
                val m = matcherAt(p, from, i)
                while (m.find()) if (m.end() == i) return true
            }
            return false
        }

        private fun codeBeforeKeyword(): CodeResult? {
            for (tok in tokens) {
                if (tok.text().none { it in '0'..'9' }) continue
                val ka = keywordAfterCandidate(tok) ?: continue
                if (qualifierAfter(ka) != null) continue
                val reject = candidateReject(tok, true)
                if (reject != null) {
                    note(reject)
                    continue
                }
                return finish(Found(tok.text().replace("-", ""), tok.start, tok.end, CodeKind.CODE, CodeStep.CODE_BEFORE_KEYWORD))
            }
            return null
        }

        /** The end of a keywords-after phrase that STARTS within 30 chars after [tok] (no digit and no ':' between), or null. */
        private fun keywordAfterCandidate(tok: Span): Int? {
            val limit = minOf(c.length, tok.end + CODE_BEFORE_REACH + KEYWORD_MAX_LENGTH)
            var best: Span? = null
            for (p in keywordsAfter) {
                val m = matcherAt(p, tok.end, limit)
                if (m.find() && (best == null || m.start() < best.start)) best = Span(m.start(), m.end())
            }
            val b = best ?: return null
            if (b.start - tok.end > CODE_BEFORE_REACH) return null
            for (i in tok.end until b.start) if (c[i] in '0'..'9' || c[i] == ':') return null
            return b.end
        }

        private fun englishVerify(): CodeResult? {
            val m = ENGLISH_VERIFY.matcher(c)
            if (!m.find()) return null
            return finish(Found(m.group(1) + m.group(2), m.start(1), m.end(2), CodeKind.CODE, CodeStep.ENGLISH_SPLIT_VERIFY))
        }

        private fun bareBank(): CodeResult? {
            val m = BARE_BANK.matcher(c)
            if (!m.matches()) return null
            return finish(Found(m.group(1), m.start(1), m.end(1), CodeKind.CODE, CodeStep.BARE_BANK_FORM))
        }

        /** The positional veto, then the result with offsets in the ORIGINAL body. */
        private fun finish(
            f: Found,
            veto: Boolean = true,
        ): CodeResult {
            if (veto) {
                for (v in vetoes) {
                    val limit = if (v.reach == Int.MAX_VALUE) Int.MAX_VALUE else f.end + v.reach
                    for (p in v.patterns) {
                        val m = p.matcher(c)
                        if (m.find() && m.start() < limit) return CodeResult.None(NoCodeReason.VETO, v.file)
                    }
                }
            }
            val tStart = toT[f.start]
            val tEnd = toT[f.end - 1] + 1
            val r = norm.origRange(tStart, tEnd)
            return CodeResult.Code(f.value, f.kind, f.step, r.first, r.last + 1)
        }
    }

    private companion object {
        const val LABEL_MAX_WORDS = 3
        const val DEFAULT_VETO_REACH = 30
        const val KEYWORD_MAX_LENGTH = 10
        const val CODE_BEFORE_REACH = 30
        const val MIN_TOKEN = 3
        const val MIN_LENGTH = 4
        const val MAX_DIGITS_ONLY = 10
        const val MAX_MIXED = 24
        val LABEL: Pattern = Pattern.compile("[^:\\n0-9]{0,25}:")
        val WS: Regex = Regex("[ \\t\\n]+")
        val PUNCT: Regex = Regex("[:\\-|()«»\"'.,،؛!*؟?]")
        val TOKEN: Pattern = Pattern.compile("[A-Za-z0-9]+(?:-[A-Za-z0-9]+)*")
        val LETTERS_ONLY: Pattern = Pattern.compile("[a-z]{6,16}|[A-Z]{6,16}")
        val PHONE: Pattern = Pattern.compile("(?:98|0)?9[0-9]{9}")
        val LANDLINE: Pattern = Pattern.compile("0?21[0-9]{8}")
        val DATE_HYPHEN: Pattern = Pattern.compile("[0-9]{4}-[0-9]{1,2}-[0-9]{1,2}|[0-9]{1,2}-[0-9]{1,2}-[0-9]{4}")
        val ENGLISH_VERIFY: Pattern =
            Pattern.compile("(?<![0-9/:,.*#-])([0-9]{3})[ ]([0-9]{3})(?![0-9])[ ]+[tT][oO][ ]+[vV][eE][rR][iI][fF][yY](?![A-Za-z])")
        val BARE_BANK: Pattern = Pattern.compile("[ \\t\\n]*\\*[^*\\n]{2,40}\\*[ \\t\\n]*([0-9]{4,8})[ \\t\\n]*")
    }
}
