package app.jubudu.domain.irfinance

import app.jubudu.domain.iranrules.CodeExtractor
import app.jubudu.domain.iranrules.CodeFlags
import app.jubudu.domain.iranrules.CodeResult
import app.jubudu.domain.iranrules.IranSenderType
import app.jubudu.domain.iranrules.RuleText
import java.util.regex.Matcher
import java.util.regex.Pattern

/**
 * The Iranian finance extractor (finance-port-spec 2): (sender, body, receive time) to a ledger entry, a balance update,
 * an authorisation record (dynamic password: join input only) or nothing. Pure and thread-safe; the data comes from [pack].
 *
 * [codeExtractor] is the independent safety net of 2.5 step 3: a message in which it finds a code never becomes a
 * Ledger or BalanceOnly result.
 */
class IrFinanceExtractor(
    val pack: IrFinancePack,
    private val codeExtractor: CodeExtractor? = null,
) {
    private class Ctx(
        val key: String,
        val data: IrCompiledBank?,
        val unverified: Boolean,
    )

    private class AmountFound(
        val rial: Long,
        val sign: Char?,
        val labelDirection: IrDirection?,
        val offset: Int,
    )

    private val cues = pack.generic
    private val guardWords = cues.guard.map { it.lowercase() }
    private val balanceNot = cues.balanceNot
    private val debitCues = cues.debit
    private val creditCues = cues.credit
    private val balanceLine: Pattern =
        Pattern.compile("^(?:${alt(cues.balance)})(?: [^0-9\\n]{0,15})? ?:? ?(-?)($AMT)(-?)(?: ?ریال)?$")
    private val accountPattern: Pattern =
        Pattern.compile("(?<![^ \\n])(?:${alt(cues.account)}) ?:? ?([iI][rR][0-9]{24}|[0-9*][0-9.*]{3,})(?![0-9/:,])")
    private val cueAmount: Pattern =
        Pattern.compile("(?:مبلغ|${alt(debitCues + creditCues)})[^0-9\\n]{0,20}($AMT) ?ریال")

    /**
     * [lastBalance] gives the account's last known balance: used only by the generic procedure to fill a missing
     * direction from the balance change (2.6 step 7).
     */
    fun extract(
        sender: String,
        body: String,
        receivedAt: Long,
        lastBalance: (IrAccount) -> Long? = { null },
    ): IrFinanceResult {
        val text = financeText(body)
        val lines = text.split('\n')
        val ctx = identify(sender, lines) ?: return IrFinanceResult.NotFinance(null, null, "sender")
        val derived = derive(ctx, text, lines, receivedAt, lastBalance)
        // The merchant is read from the normalised text; show it as the sender wrote it.
        val result =
            if (derived is IrFinanceResult.Authorisation && derived.merchant != null) {
                derived.copy(merchant = OriginalSpelling.of(body, derived.merchant))
            } else {
                derived
            }
        return veto(result, body, sender)
    }

    /**
     * Split message (2.7): the caller found that [first] failed every template and [second] (the next row of the same
     * sender) starts with a line break and arrived within 120 s. Returns the result of the joined bodies, or null when
     * the pair does not qualify. The second row derives the transaction, the first derives nothing.
     */
    fun extractSplit(
        sender: String,
        first: String,
        firstAt: Long,
        second: String,
        secondAt: Long,
        lastBalance: (IrAccount) -> Long? = { null },
    ): IrFinanceResult? {
        if (!(second.startsWith("\n") || second.startsWith("\r"))) return null
        if (secondAt - firstAt !in 0..SPLIT_WINDOW_MS) return null
        return extract(sender, first + second, secondAt, lastBalance)
    }

    private fun identify(
        sender: String,
        lines: List<String>,
    ): Ctx? {
        val raw = sender.trim().lowercase()
        val plusNumber = raw.length > 1 && raw[0] == '+' && raw.drop(1).all(Char::isDigit)
        val senderKey = if (plusNumber) raw.drop(1) else raw
        // Ids are listed in either form (with or without a leading plus): try the sender as written first.
        for (key in listOf(raw, senderKey).distinct()) {
            pack.bankBySender(key)?.let { return Ctx(it.key, it, false) }
            pack.genericBySender(key)?.let { return Ctx(it.key, pack.bankByKey(it.key), false) }
        }
        val type = IranSenderType.of(sender)
        if (type != IranSenderType.ALPHA && type != IranSenderType.SHORT) return null
        val first = lines.firstOrNull().orEmpty()
        pack.bankByHeader(first)?.let { return Ctx(it.key, it, true) }
        pack.genericByHeader(first)?.let { return Ctx(it.key, pack.bankByKey(it.key), true) }
        // Any other sender id of a listed bank (spec 8.2 default 8): the id spells the bank key, or a header line
        // within the first three lines names the bank. Accepted with the unverified flag and lower confidence.
        pack.genericBySenderName(senderKey)?.let { return Ctx(it.key, pack.bankByKey(it.key), true) }
        lines.take(HEADER_LINES).firstNotNullOfOrNull { pack.genericByHeader(it) }?.let {
            return Ctx(it.key, pack.bankByKey(it.key), true)
        }
        return null
    }

    private fun derive(
        ctx: Ctx,
        text: String,
        lines: List<String>,
        receivedAt: Long,
        lastBalance: (IrAccount) -> Long?,
    ): IrFinanceResult {
        val bank = ctx.data
        if (bank != null) {
            for (t in bank.templates) {
                if (t.data.requires == "sender" && ctx.unverified) continue
                val m = t.pattern.matcher(text)
                if (m.matches()) return fromTemplate(ctx, bank, t, m, receivedAt)
            }
        }
        return generic(ctx, text, lines, receivedAt, lastBalance)
    }

    private fun veto(
        result: IrFinanceResult,
        body: String,
        sender: String,
    ): IrFinanceResult {
        val extractor = codeExtractor ?: return result
        val (bank, ruleId) =
            when (result) {
                is IrFinanceResult.Ledger -> result.bank to result.ruleId
                is IrFinanceResult.BalanceOnly -> result.bank to result.ruleId
                else -> return result
            }
        return if (extractor.extract(body, sender, CodeFlags()) is CodeResult.Code) {
            IrFinanceResult.NotFinance(bank, ruleId, "code")
        } else {
            result
        }
    }

    // ---- templates (2.2) ----

    private fun fromTemplate(
        ctx: Ctx,
        bank: IrCompiledBank,
        t: IrCompiledTemplate,
        m: Matcher,
        receivedAt: Long,
    ): IrFinanceResult {
        val d = t.data
        val ruleId = "fin:${bank.key}:${d.id}"
        val v = HashMap<String, String>()
        d.groups.forEachIndexed { i, name -> m.group(i + 1)?.let { v[name] = it } }
        return when (d.templateClass) {
            "txn" -> ledger(ctx, bank, d, ruleId, v, receivedAt)
            "balance" -> balanceOnly(bank, ruleId, v, receivedAt)
            "otp-purchase", "otp-transfer", "otp-ticket" -> authorisation(bank, d, ruleId, v, receivedAt)
            "otp-other" -> IrFinanceResult.NotFinance(bank.key, ruleId, "code")
            else -> IrFinanceResult.NotFinance(bank.key, ruleId, d.templateClass)
        }
    }

    private fun choice(
        d: IrTemplateData,
        name: String,
        v: Map<String, String>,
    ): String? {
        val raw = squash(v[name] ?: return null)
        return d.choices[name]?.firstOrNull { it.size >= 2 && squash(it[0]) == raw }?.get(1)
    }

    private fun instant(
        v: Map<String, String>,
        receivedAt: Long,
    ): IrInstant {
        val format =
            when {
                "date:md" in v -> IrDateFormat.MONTH_DAY
                "date:mmdd" in v -> IrDateFormat.MMDD
                else -> IrDateFormat.DATE
            }
        val dateText = v["date"] ?: v["date:md"] ?: v["date:mmdd"]
        return IrDate.resolve(dateText, v["time"], format, receivedAt)
    }

    private fun ledger(
        ctx: Ctx,
        bank: IrCompiledBank,
        d: IrTemplateData,
        ruleId: String,
        v: Map<String, String>,
        receivedAt: Long,
    ): IrFinanceResult {
        val signed = v["amount:signed"]?.let { IrAmount.parseSigned(it, bank.unit) }
        val amount =
            signed?.rial ?: v["amount"]?.let { IrAmount.parse(it, bank.unit) }
                ?: return IrFinanceResult.NotFinance(bank.key, ruleId, "no-amount")
        val direction =
            when (choice(d, "dir", v) ?: d.dir) {
                "debit" -> IrDirection.DEBIT
                "credit" -> IrDirection.CREDIT
                else -> signed?.let { if (it.negative) IrDirection.DEBIT else IrDirection.CREDIT }
            } ?: return IrFinanceResult.NotFinance(bank.key, ruleId, "no-direction")
        val op = v["op"]?.trim()
        val kind =
            d.kind.ifEmpty { null }
                ?: choice(d, "kind", v)
                ?: choice(d, "flag", v)
                ?: op?.let { bank.kindOfOp(it) }
                ?: "other"
        val at = instant(v, receivedAt)
        return IrFinanceResult.Ledger(
            bank = bank.key,
            ruleId = ruleId,
            direction = direction,
            amountRial = amount,
            balanceRial = v["balance"]?.let { IrAmount.parseBalance(it, bank.unit) },
            account = IrAccount.of(bank.key, v["account"]) ?: IrAccount.main(bank.key),
            occurredAt = at.epochMillis,
            timeSource = at.source,
            kind = kind,
            opText = op,
            counterparty = null,
            confidence = IrConfidence.TEMPLATE,
            unverifiedSender = ctx.unverified,
        )
    }

    private fun balanceOnly(
        bank: IrCompiledBank,
        ruleId: String,
        v: Map<String, String>,
        receivedAt: Long,
    ): IrFinanceResult {
        val balance =
            v["balance"]?.let { IrAmount.parseBalance(it, bank.unit) }
                ?: return IrFinanceResult.NotFinance(bank.key, ruleId, "no-amount")
        return IrFinanceResult.BalanceOnly(
            bank = bank.key,
            ruleId = ruleId,
            balanceRial = balance,
            account = IrAccount.of(bank.key, v["account"]) ?: IrAccount.main(bank.key),
            at = instant(v, receivedAt).epochMillis,
            confidence = IrConfidence.TEMPLATE,
        )
    }

    private fun authorisation(
        bank: IrCompiledBank,
        d: IrTemplateData,
        ruleId: String,
        v: Map<String, String>,
        receivedAt: Long,
    ): IrFinanceResult {
        val amount =
            v["amount"]?.let { IrAmount.parse(it, bank.unit) }
                ?: return IrFinanceResult.NotFinance(bank.key, ruleId, "code")
        val kind =
            choice(d, "kind", v) ?: d.kind.ifEmpty { null }
                ?: when (d.templateClass) {
                    "otp-purchase" -> "purchase"
                    "otp-transfer" -> "card-transfer"
                    else -> "ticket"
                }
        return IrFinanceResult.Authorisation(
            bank = bank.key,
            ruleId = ruleId,
            kind = kind,
            amountRial = amount,
            merchant = v["merchant"]?.trim()?.take(MERCHANT_MAX)?.ifEmpty { null },
            counterpartyCard = v["card"]?.let { IrAccount.of(bank.key, it)?.part },
            at = instant(v, receivedAt).epochMillis,
        )
    }

    // ---- generic procedure (2.6) ----

    private fun generic(
        ctx: Ctx,
        text: String,
        lines: List<String>,
        receivedAt: Long,
        lastBalance: (IrAccount) -> Long?,
    ): IrFinanceResult {
        val lower = text.lowercase()
        guardWords.firstOrNull { lower.contains(it) }?.let {
            return IrFinanceResult.NotFinance(ctx.key, GENERIC_RULE, "guard:$it")
        }
        val unit = ctx.data?.unit ?: IrUnit.RIAL
        var balance: Long? = null
        var balanceIndex = -1
        for ((i, line) in lines.withIndex()) {
            if (balanceNot.any { line.contains(it) }) continue
            val m = balanceLine.matcher(line)
            if (!m.matches()) continue
            val parsed = IrAmount.parseBalance(m.group(1) + m.group(2) + m.group(3), unit)
            if (parsed != null) {
                balance = parsed
                balanceIndex = i
                break
            }
        }
        val found = findAmount(lines, balanceIndex, unit)
        val account = accountPattern.matcher(text).let { if (it.find()) IrAccount.of(ctx.key, it.group(1)) else null }
        val values = HashMap<String, String>()
        firstMatch(DATE_FULL, text)?.let { values["date"] = it }
        if ("date" !in values) firstMatch(DATE_MD, text)?.let { values["date:md"] = it }
        if (values.isEmpty()) firstMatch(DATE_MMDD, text)?.let { values["date:mmdd"] = it }
        firstMatch(TIME, text)?.let { values["time"] = it }
        if (found == null) {
            if (balance != null && ctx.data == null) {
                return IrFinanceResult.BalanceOnly(
                    bank = ctx.key,
                    ruleId = GENERIC_RULE,
                    balanceRial = balance,
                    account = account ?: IrAccount.main(ctx.key),
                    at = instant(values, receivedAt).epochMillis,
                    confidence = IrConfidence.GENERIC,
                )
            }
            return IrFinanceResult.NotFinance(ctx.key, GENERIC_RULE, "no-amount")
        }
        if (balance == null && account == null) return IrFinanceResult.NotFinance(ctx.key, GENERIC_RULE, "no-amount")
        if (ctx.data != null && (balance == null || values.keys.none { it.startsWith("date") })) {
            return IrFinanceResult.NotFinance(ctx.key, GENERIC_RULE, "incomplete")
        }
        val ledgerAccount = account ?: IrAccount.main(ctx.key)
        val direction =
            direction(text, found)
                ?: fromBalanceChange(found.rial, balance, lastBalance(ledgerAccount))
                ?: return IrFinanceResult.NotFinance(ctx.key, GENERIC_RULE, "direction")
        val at = instant(values, receivedAt)
        return IrFinanceResult.Ledger(
            bank = ctx.key,
            ruleId = GENERIC_RULE,
            direction = direction,
            amountRial = found.rial,
            balanceRial = balance,
            account = ledgerAccount,
            occurredAt = at.epochMillis,
            timeSource = at.source,
            kind = "other",
            opText = null,
            counterparty = null,
            confidence = IrConfidence.GENERIC,
            unverifiedSender = ctx.unverified,
        )
    }

    private fun findAmount(
        lines: List<String>,
        skip: Int,
        unit: IrUnit,
    ): AmountFound? {
        val offsets = IntArray(lines.size)
        var pos = 0
        for (i in lines.indices) {
            offsets[i] = pos
            pos += lines[i].length + 1
        }
        // a. label: [sign]amount[sign] [Rial]
        for ((i, line) in lines.withIndex()) {
            if (i == skip) continue
            val m = LABEL_AMOUNT.matcher(line)
            if (!m.matches()) continue
            val label = m.group(1).trim()
            if (REF_START.any { label.startsWith(it) } || REF_END.any { label.endsWith(it) }) continue
            val sign = signOf(m.group(2), m.group(4)) ?: continue
            val rial = IrAmount.parse(m.group(3), unit) ?: continue
            val labelDirection = directionOf(label)
            val grouped = !m.group(3).all { it in '0'..'9' }
            if (label.startsWith("مبلغ") || sign != ' ' || labelDirection != null || grouped) {
                return AmountFound(rial, sign.takeIf { it != ' ' }, labelDirection, offsets[i])
            }
        }
        // b. a line that is only a signed amount
        for ((i, line) in lines.withIndex()) {
            if (i == skip) continue
            val m = SIGNED_ONLY.matcher(line)
            if (!m.matches()) continue
            val sign = (m.group(1) ?: m.group(4)).first()
            val rial = IrAmount.parse(m.group(2) ?: m.group(3), unit) ?: continue
            return AmountFound(rial, sign, null, offsets[i])
        }
        // c. keyword then amount and the Rial word on one line
        for ((i, line) in lines.withIndex()) {
            if (i == skip) continue
            val m = cueAmount.matcher(line)
            if (!m.find()) continue
            val rial = IrAmount.parse(m.group(1), unit) ?: continue
            return AmountFound(rial, null, directionOf(m.group()), offsets[i])
        }
        return null
    }

    /** `' '` for no sign, the sign, or null when both sides carry one. */
    private fun signOf(
        before: String,
        after: String,
    ): Char? =
        when {
            before.isNotEmpty() && after.isNotEmpty() -> null
            before.isNotEmpty() -> before[0]
            after.isNotEmpty() -> after[0]
            else -> ' '
        }

    private fun directionOf(s: String): IrDirection? {
        val debit = debitCues.map { s.indexOf(it) }.filter { it >= 0 }.minOrNull()
        val credit = creditCues.map { s.indexOf(it) }.filter { it >= 0 }.minOrNull()
        return when {
            debit == null && credit == null -> null
            credit == null -> IrDirection.DEBIT
            debit == null -> IrDirection.CREDIT
            debit <= credit -> IrDirection.DEBIT
            else -> IrDirection.CREDIT
        }
    }

    /** The sign, else the label cue, else the nearest cue before the amount line, else the first cue after it. */
    private fun direction(
        text: String,
        found: AmountFound,
    ): IrDirection? {
        when (found.sign) {
            '-' -> return IrDirection.DEBIT
            '+' -> return IrDirection.CREDIT
        }
        found.labelDirection?.let { return it }
        val positions = ArrayList<Pair<Int, IrDirection>>()
        for (c in debitCues) occurrences(text, c).forEach { positions.add(it to IrDirection.DEBIT) }
        for (c in creditCues) occurrences(text, c).forEach { positions.add(it to IrDirection.CREDIT) }
        positions.sortBy { it.first }
        return positions.lastOrNull { it.first < found.offset }?.second
            ?: positions.firstOrNull { it.first >= found.offset }?.second
    }

    private fun fromBalanceChange(
        amount: Long,
        balance: Long?,
        previous: Long?,
    ): IrDirection? {
        if (balance == null || previous == null) return null
        return when (balance) {
            previous + amount -> IrDirection.CREDIT
            previous - amount -> IrDirection.DEBIT
            else -> null
        }
    }

    private fun occurrences(
        text: String,
        word: String,
    ): List<Int> {
        val out = ArrayList<Int>()
        var i = text.indexOf(word)
        while (i >= 0) {
            out.add(i)
            i = text.indexOf(word, i + 1)
        }
        return out
    }

    private fun firstMatch(
        p: Pattern,
        text: String,
    ): String? = p.matcher(text).let { if (it.find()) it.group(1) else null }

    companion object {
        private const val GENERIC_RULE = "fin:generic"
        private const val MERCHANT_MAX = 40
        private const val SPLIT_WINDOW_MS = 120_000L
        private const val HEADER_LINES = 3
        private const val AMT = "[0-9]{1,3}(?:[,.،][0-9]{3})+|[0-9]+"

        private val LABEL_AMOUNT = Pattern.compile("^([^0-9:\\n]{1,30}) ?: ?([-+]?)($AMT)([-+]?)(?: ?ریال)?$")
        private val SIGNED_ONLY = Pattern.compile("^(?:([-+])($AMT)|($AMT)([-+]))$")
        private val DATE_FULL = Pattern.compile("(?<![0-9/])([0-9]{1,4}/[0-9]{1,2}/[0-9]{1,4})(?![0-9/])")
        private val DATE_MD = Pattern.compile("(?<![0-9/])([0-9]{1,2}/[0-9]{1,2})(?![0-9/])")
        private val DATE_MMDD = Pattern.compile("(?<![0-9])([0-9]{4})-(?=[0-9]{1,2}:[0-9]{2})")
        private val TIME = Pattern.compile("(?<![0-9:])([0-9]{1,2}:[0-9]{2}(?::[0-9]{2})?)(?![0-9:])")
        private val REF_START =
            listOf(
                "حساب",
                "سپرده",
                "کارت",
                "شناسه",
                "کد",
                "رمز",
                "تاریخ",
                "ساعت",
                "زمان",
                "مستند",
                "پیگیری",
                "ترمینال",
                "شماره",
                "از",
                "به",
            )
        private val REF_END = listOf("از", "به", "حساب", "کارت", "سپرده")
        private val SPACES = Regex("[ \t]+")

        private fun alt(words: List<String>): String = words.joinToString("|") { Pattern.quote(it) }

        private fun squash(s: String): String = s.trim().replace(SPACES, " ")

        /**
         * Finance text (2.0): the rule-text normalisation, then runs of spaces collapsed, every line trimmed, trailing empty
         * lines dropped. Leading empty lines are kept (the split-message rule needs them).
         */
        fun financeText(body: String): String =
            RuleText
                .of(body)
                .split('\n')
                .map { it.replace(SPACES, " ").trim() }
                .dropLastWhile { it.isEmpty() }
                .joinToString("\n")
    }
}
