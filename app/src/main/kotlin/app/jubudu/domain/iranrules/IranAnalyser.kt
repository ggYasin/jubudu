package app.jubudu.domain.iranrules

import app.jubudu.domain.text.PersianText
import java.util.IdentityHashMap
import java.util.regex.Pattern

/**
 * The analysis of rules-port-spec 2.5.1-2.5.2: a pure function of the message text, the sender and the code signal. One
 * instance serves one [IranPack] snapshot (batch paths reuse it); it keeps no per-message state, so it is thread safe.
 *
 * The protect class is the first applicable one in [PROTECT_ORDER]; every enabled block family whose header conditions hold is
 * evaluated phrase by phrase (a block phrase fires when its first occurrence meets the section conditions of 2.5.2, a protect phrase when one of its
 * first 64 occurrences does).
 */
class IranAnalyser(
    private val pack: IranPack,
) {
    private val scanner: IranLinkScanner =
        IranLinkScanner(
            buildSet {
                for (h in pack.linkHostsGeneric) h.substringAfterLast('.').let(::add)
                for (b in pack.brands) for (d in b.domains) d.substringAfterLast('.').let(::add)
            },
        )

    private val genericHosts: Set<String> = pack.linkHostsGeneric.mapTo(HashSet()) { it.lowercase() }

    private val domainPatterns: Map<String, Pattern> =
        buildMap {
            for (b in pack.brands) {
                if (b.type == PLATFORM) continue
                for (d in b.domains) {
                    val dl = d.lowercase()
                    val esc = dl.replace(".", "\\.").replace("-", "\\-")
                    put(dl, Pattern.compile("(?<![A-Za-z0-9-])$esc(?![A-Za-z0-9-])(?!\\.[A-Za-z0-9])"))
                }
            }
        }

    private val protectClasses: List<PackFamily> =
        pack.protectClasses.sortedBy { f -> PROTECT_ORDER.indexOf(f.name).let { if (it < 0) PROTECT_ORDER.size else it } }

    private val blockFamilies: List<PackFamily> = pack.blockFamilies.filter { it.enabled && it.outcomeOverride != PackOutcome.OK }

    /** [body] is the ORIGINAL body (offsets of the hits refer to it as well as to the rule text); [senderKey] is `SenderNormalizer.normalize(sender)`. */
    fun analyse(
        body: String,
        sender: String,
        senderKey: String,
        isContact: Boolean,
        code: IranCodeSignal = IranCodeSignal.NONE,
    ): IranAnalysis {
        val normalized = PersianText.normalize(body.take(RuleText.MAX_LENGTH))
        val t = RuleText.fold(normalized.text)
        val senderType = IranSenderType.of(sender)
        val links = scanner.links(t)
        val domains = LinkedHashSet<String>()
        for (l in links) {
            val d = IranLinkScanner.registrableDomain(l.host) ?: continue
            if (d !in genericHosts) domains.add(d)
        }
        val run = Run(t, normalized, senderType, isContact, code, links.isNotEmpty())
        run.brands = recognise(run, senderKey)
        run.senderBrandType = run.brands.firstOrNull { BrandVia.SENDER_ID in it.via }?.type

        var protect: String? = null
        var protectHits: List<PhraseHit> = emptyList()
        for (cls in protectClasses) {
            if (!headerHolds(cls.header, run)) continue
            val hits =
                when {
                    cls.header["requires_code"] == "yes" -> if (code.protects) emptyList() else continue
                    cls.header["match"] == "always" -> emptyList()
                    else -> phraseHits(run, cls, protect = true).ifEmpty { continue }
                }
            protect = cls.name
            protectHits = hits
            break
        }

        val families = LinkedHashMap<String, List<PhraseHit>>()
        for (f in blockFamilies) {
            if (!headerHolds(f.header, run)) continue
            val hits = phraseHits(run, f, protect = false)
            if (hits.isEmpty()) continue
            val structural = f.header["structural"]?.split(',')?.any { it.trim() == senderType.key } == true
            families[f.name] =
                if (structural) {
                    hits +
                        PhraseHit(
                            f.name,
                            PhraseHit.STRUCTURAL_ID,
                            PhraseHit.STRUCTURAL_ID,
                            PackStrength.WEAK,
                            PhraseHit.ROLE_STRUCTURAL,
                            -1,
                            -1,
                            -1,
                            -1,
                        )
                } else {
                    hits
                }
        }
        return IranAnalysis(
            ruleText = t,
            senderKey = senderKey,
            senderType = senderType,
            isContact = isContact,
            code = code,
            hasLink = run.hasLink,
            linkDomains = domains.toList(),
            senderBrand = run.brands.firstOrNull { BrandVia.SENDER_ID in it.via }?.key,
            brands = run.brands,
            protectClass = protect,
            protectHits = protectHits,
            families = families,
            optOutFooter = run.optOut,
        )
    }

    /** Everything one analysis computes about the text, shared by the phrase conditions. */
    private inner class Run(
        val t: String,
        val normalized: PersianText.Normalized,
        val senderType: IranSenderType,
        val isContact: Boolean,
        val code: IranCodeSignal,
        val hasLink: Boolean,
    ) {
        val tl: String = t.lowercase()
        var brands: List<BrandMatch> = emptyList()
        var senderBrandType: String? = null

        /** Brand, start of the leftmost match of one of its names. */
        val nameStarts = ArrayList<Pair<PackBrand, Int>>()
        private val matchCache = IdentityHashMap<CompiledText, Boolean>()

        /** Whether [c] matches anywhere in the text (cached: many phrases share one `with` list). */
        fun matchesAnywhere(c: CompiledText): Boolean =
            matchCache.getOrPut(c) { (c.literal.isEmpty() || tl.contains(c.literal.lowercase())) && c.pattern.matcher(t).find() }

        val optOut: Boolean by lazy(LazyThreadSafetyMode.NONE) {
            blockFamilies.any { f ->
                f.phrases.any { p ->
                    p.section.role == ROLE_MARKER &&
                        evalPhrase(this, f, p, protect = false) != null
                }
            }
        }
        val amountAnywhere: Boolean by lazy(LazyThreadSafetyMode.NONE) { AMOUNT.matcher(t).find() }
    }

    private fun recognise(
        run: Run,
        senderKey: String,
    ): List<BrandMatch> {
        val vias = LinkedHashMap<String, MutableSet<BrandVia>>()
        val types = HashMap<String, String>()
        (pack.brandForSenderId(senderKey) ?: pack.brandForSenderId(senderKey.uppercase()))?.let {
            vias.getOrPut(it.key) { LinkedHashSet() }.add(BrandVia.SENDER_ID)
            types[it.key] = it.type
        }
        for (b in pack.brands) {
            if (b.type == PLATFORM) continue
            for (n in b.names) {
                if (n.literal.isNotEmpty() && !run.tl.contains(n.literal.lowercase())) continue
                val m = n.pattern.matcher(run.t)
                if (m.find()) {
                    vias.getOrPut(b.key) { LinkedHashSet() }.add(BrandVia.NAME)
                    types[b.key] = b.type
                    run.nameStarts.add(b to m.start())
                }
            }
            for (d in b.domains) {
                val p = domainPatterns[d.lowercase()] ?: continue
                if (run.tl.contains(d.lowercase()) && p.matcher(run.tl).find()) {
                    vias.getOrPut(b.key) { LinkedHashSet() }.add(BrandVia.DOMAIN)
                    types[b.key] = b.type
                }
            }
        }
        return vias.map { (k, v) -> BrandMatch(k, types.getValue(k), v) }
    }

    /** Header conditions `senders`, `not_senders` and `requires` (spec 1.2). */
    private fun headerHolds(
        header: Map<String, String>,
        run: Run,
    ): Boolean {
        header["senders"]?.let { s -> if (s.split(',').none { it.trim() == run.senderType.key }) return false }
        header["not_senders"]?.let { s -> if (s.split(',').any { it.trim() == run.senderType.key }) return false }
        val requires = header["requires"] ?: return true
        for (raw in requires.split(',')) {
            val neg = raw.trim().startsWith("!")
            val token = raw.trim().removePrefix("!")
            val v =
                when (token) {
                    "link" -> run.hasLink
                    "nolink" -> !run.hasLink
                    "optout" -> run.optOut
                    "amount" -> run.amountAnywhere
                    "contact" -> run.isContact
                    else -> return false
                }
            if (v == neg) return false
        }
        return true
    }

    private fun phraseHits(
        run: Run,
        family: PackFamily,
        protect: Boolean,
    ): List<PhraseHit> =
        family.phrases
            .mapNotNull { evalPhrase(run, family, it, protect) }
            .sortedWith(compareBy({ it.ruleStart }, { it.phraseId }))

    private fun evalPhrase(
        run: Run,
        family: PackFamily,
        phrase: PackPhrase,
        protect: Boolean,
    ): PhraseHit? {
        val lit = phrase.literal
        if (lit.isNotEmpty() && !run.tl.contains(lit.lowercase())) return null
        val sec = phrase.section
        if (sec.with.isNotEmpty() && sec.with.none { run.matchesAnywhere(it) }) return null
        val m = phrase.pattern.matcher(run.t)
        // A block phrase is judged on its FIRST occurrence only (as the measured algorithm); a protect phrase on any of its
        // first MAX_OCCURRENCES (hides less).
        val limit = if (protect) MAX_OCCURRENCES else 1
        var seen = 0
        while (seen < limit && m.find()) {
            seen++
            if (sectionHolds(run, sec, m.start(), m.end(), protect)) {
                val r = if (m.end() > m.start()) run.normalized.origRange(m.start(), m.end()) else IntRange.EMPTY
                return PhraseHit(
                    family = family.name,
                    phraseId = phrase.id,
                    text = phrase.text,
                    strength = sec.strength ?: family.strength ?: PackStrength.MEDIUM,
                    role = sec.role,
                    ruleStart = m.start(),
                    ruleEnd = m.end(),
                    origStart = if (r.isEmpty()) -1 else r.first,
                    origEnd = if (r.isEmpty()) -1 else r.last + 1,
                )
            }
        }
        return null
    }

    /** The section conditions of spec 2.5.2 for one match [start, end). An unknown `needs` token fails for a block phrase and holds for a protect phrase. */
    private fun sectionHolds(
        run: Run,
        sec: PackSection,
        start: Int,
        end: Int,
        protect: Boolean,
    ): Boolean {
        sec.head?.let { if (start > it) return false }
        val needs = sec.needs ?: return true
        val reach = sec.reach ?: DEFAULT_REACH
        for (raw in needs.split('+')) {
            val token = raw.trim()
            val ok =
                when {
                    token == "number" -> NUMBER.matcher(window(run.t, end, reach)).find()
                    token == "amount" -> AMOUNT.matcher(window(run.t, end, reach)).find()
                    token == "nolink" -> !run.hasLink
                    token == "not-after" -> !placeWordBefore(run, sec.words, start)
                    token == "brand-sender" || token.startsWith("brand-sender:") -> brandSender(run, typesOf(token))
                    token.startsWith("brand:") -> typesOf(token).let { ty -> run.brands.any { ty.isEmpty() || it.type in ty } }
                    else -> protect
                }
            if (!ok) return false
        }
        return true
    }

    private fun typesOf(token: String): Set<String> =
        token
            .substringAfter(':', "")
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()

    /** The text after a match: at most [reach] characters, on the same line. */
    private fun window(
        t: String,
        from: Int,
        reach: Int,
    ): String {
        val to = minOf(t.length, from + reach)
        val w = t.substring(from, to)
        val nl = w.indexOf('\n')
        return if (nl >= 0) w.substring(0, nl) else w
    }

    /** `needs=brand-sender`: the sender id's brand has one of [types], or such a brand's name opens the message (spec 2.5.2). */
    private fun brandSender(
        run: Run,
        types: Set<String>,
    ): Boolean {
        run.senderBrandType?.let { if (types.isEmpty() || it in types) return true }
        return run.nameStarts.any { (b, start) ->
            (types.isEmpty() || b.type in types) && start <= BRAND_HEAD && openingOnly(run.t.substring(0, start))
        }
    }

    /** Nothing but non-letters and non-digits (stars, quotes, guillemets, colon, dash, emoji, white space) before the name. */
    private fun openingOnly(prefix: String): Boolean = !LETTER_OR_DIGIT.matcher(prefix.replace("بانک", "")).find()

    /**
     * `needs=not-after`: a place word ends within the 25 characters before the match.
     * DELIBERATE DIFFERENCE from the lab: the lab rejects a cue only when a place word ends right before it (white space
     * between); this window is wider, so a cue inside a place name further along is rejected too. It hides less (a state cue
     * is dropped, never added); on the owner's inbox it changes no outcome.
     */
    private fun placeWordBefore(
        run: Run,
        words: List<CompiledText>,
        start: Int,
    ): Boolean {
        val from = maxOf(0, start - PLACE_WINDOW)
        for (w in words) {
            if (w.literal.isNotEmpty() && !run.tl.contains(w.literal.lowercase())) continue
            val m = w.pattern.matcher(run.t)
            m.region(from, start)
            m.useTransparentBounds(true)
            m.useAnchoringBounds(false)
            if (m.find()) return true
        }
        return false
    }

    companion object {
        /** The order of spec 2.5.1; the first applicable class is the one reported. */
        val PROTECT_ORDER = listOf("code", "contact", "missedcall", "bank", "order", "public-safety", "service")

        const val ROLE_MARKER = "marker"
        private const val PLATFORM = "platform"
        private const val DEFAULT_REACH = 25
        private const val PLACE_WINDOW = 25
        private const val BRAND_HEAD = 40
        private const val MAX_OCCURRENCES = 64

        private val NUMBER = Pattern.compile("[0-9][0-9,.]{2,}|(?<![0-9])[0-9]+[ \\t]*(?:ریال|تومان|تومن)")
        private val LETTER_OR_DIGIT = Pattern.compile("[" + PhraseCompiler.LETTER_CLASS + "0-9]")
        private val AMOUNT =
            Pattern.compile(
                "(?<![0-9])[0-9]{1,3}(?:,[0-9]{3})+|(?<![0-9])[0-9]+[ \\t]*(?:ریال|تومان|تومن)|(?<![0-9])[+\\-\\u2212][0-9]" +
                    "|(?<![0-9])[0-9][0-9,]*[+\\-\\u2212](?![0-9])",
            )
    }
}
