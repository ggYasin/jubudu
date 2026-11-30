package app.jubudu.domain.iranrules

import app.jubudu.data.repository.SenderNormalizer
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The analysis of rules-port-spec 2.2 and 2.5.1-2.5.2, unit by unit, on the real pack. */
class IranAnalyserTest {
    private val asset = IranPackAsset.parse(IranPackTestSupport.repoFile("app/src/main/assets/rules/iran/pack.json").readText())
    private val base = IranPackMerge.base(asset) { SenderNormalizer.normalize(it, null) }
    private val pack = IranPackMerge.merge(base, IranOverlay.EMPTY)
    private val analyser = IranAnalyser(pack)

    private fun analyse(
        body: String,
        sender: String = "+989000000001",
        contact: Boolean = false,
        code: IranCodeSignal = IranCodeSignal.NONE,
        a: IranAnalyser = analyser,
    ) = a.analyse(body, sender, SenderNormalizer.normalize(sender, null), contact, code)

    @Test
    fun senderTypes() {
        val cases =
            mapOf(
                "Irancell" to IranSenderType.ALPHA,
                "Bank-X" to IranSenderType.ALPHA,
                "+989000000001" to IranSenderType.MOBILE,
                "09000000001" to IranSenderType.MOBILE,
                "00989000000001" to IranSenderType.MOBILE,
                "۰۹۰۰۰۰۰۰۰۰۱" to IranSenderType.MOBILE,
                "9500000001" to IranSenderType.MOBILE,
                "9900000001" to IranSenderType.MOBILE,
                "9600000001" to IranSenderType.SHORT,
                "30001234" to IranSenderType.BULK,
                "+983000123456" to IranSenderType.BULK,
                "98200035" to IranSenderType.BULK,
                "2000123" to IranSenderType.BULK,
                "20001" to IranSenderType.SHORT,
                "33331234" to IranSenderType.BULK,
                "02122220000" to IranSenderType.LANDLINE,
                "+982122220000" to IranSenderType.LANDLINE,
                "5122220000" to IranSenderType.LANDLINE,
                "1234" to IranSenderType.SHORT,
                "" to IranSenderType.ALPHA,
                "فروشگاه" to IranSenderType.ALPHA,
                "٠٩٠٠٠٠٠٠٠٠١" to IranSenderType.MOBILE,
            )
        for ((s, t) in cases) assertThat(IranSenderType.of(s)).isEqualTo(t)
        assertThat(IranSenderType.ALPHA.isPlainNumber).isFalse()
        assertThat(IranSenderType.SHORT.isPlainNumber).isTrue()
    }

    @Test
    fun linkDomainsAreRegistrableAndSkipGenericHosts() {
        val a =
            analyse(
                "https://www.pay.example.co.ir/a?x=1 and http://shop.example.com ، example.com/b، bit.ly/abc ، t.me/xyz ، www.second.org " +
                    "و a@b.com و README.txt",
            )
        assertThat(a.hasLink).isTrue()
        assertThat(a.linkDomains).containsExactly("example.co.ir", "example.com", "second.org").inOrder()
    }

    @Test
    fun noLinkForPlainTextNumbersAndAddresses() {
        for (t in listOf("سلام", "قیمت 12.5 تومان", "user@example.com", "file.txt", "ab.c", "")) assertThat(analyse(t).hasLink).isFalse()
        assertThat(analyse("example.ir").hasLink).isTrue()
        assertThat(analyse("(example.ir)").hasLink).isTrue()
        assertThat(analyse("مراجعه کنید به example.ir.").linkDomains).containsExactly("example.ir")
    }

    @Test
    fun registrableDomainRule() {
        assertThat(IranLinkScanner.registrableDomain("a.b.example.com")).isEqualTo("example.com")
        assertThat(IranLinkScanner.registrableDomain("a.example.co.ir")).isEqualTo("example.co.ir")
        assertThat(IranLinkScanner.registrableDomain("example.ac.ir")).isEqualTo("example.ac.ir")
        assertThat(IranLinkScanner.registrableDomain("x.example.ac.ir")).isEqualTo("example.ac.ir")
        assertThat(IranLinkScanner.registrableDomain("localhost")).isNull()
        assertThat(IranLinkScanner.registrableDomain("1.2.3.4")).isNull()
    }

    @Test
    fun brandsBySenderIdNameAndDomain() {
        val byId = analyse("سلام", sender = "Irancell")
        assertThat(byId.senderBrand).isEqualTo("irancell")
        assertThat(byId.brands.single().via).containsExactly(BrandVia.SENDER_ID)
        val byName = analyse("پیام از همراه اول برای شما")
        assertThat(byName.brands.map { it.key }).containsExactly("mci")
        assertThat(byName.brands.single().via).containsExactly(BrandVia.NAME)
        assertThat(byName.brandTypes).containsExactly("operator")
        val byDomain = analyse("مراجعه کنید به https://pay.bpi.ir/x")
        assertThat(byDomain.brands.map { it.key }).containsExactly("pasargad")
        assertThat(byDomain.brands.single().via).containsExactly(BrandVia.DOMAIN)
        assertThat(analyse("مراجعه کنید به notbpi.ir").brands).isEmpty()
        assertThat(analyse("مراجعه کنید به bpi.ir.example.com").brands).isEmpty()
        val all = analyse("همراه اول و bpi.ir", sender = "Irancell")
        assertThat(all.brands.map { it.key }).containsExactly("irancell", "mci", "pasargad")
        assertThat(all.relationshipKeys).containsAtLeast("s:IRANCELL", "b:irancell", "b:mci", "b:pasargad", "d:bpi.ir")
    }

    @Test
    fun aPlatformGroupsOnlyThroughItsOwnSenderId() {
        assertThat(analyse("روبیکا").brands).isEmpty()
        val own = analyse("سلام", sender = "rubika")
        assertThat(own.brands.map { it.key }).containsExactly("rubika")
    }

    @Test
    fun relationshipKeysCarryTheDomainsOfLinks() {
        val a = analyse("برو به https://example.com/x و bit.ly/a", sender = "Shop")
        assertThat(a.relationshipKeys).containsExactly("s:SHOP", "d:example.com").inOrder()
    }

    @Test
    fun hitsCarryIdsAndOffsetsInTheOriginalText() {
        val body = "سلام تَخفيف ويژه"
        val a = analyse(body)
        val hit = a.families.getValue("marketing").single { it.text == "*تخفیف*" }
        assertThat(hit.phraseId).startsWith("marketing:")
        assertThat(body.substring(hit.origStart, hit.origEnd)).isEqualTo("تَخفيف")
        assertThat(a.ruleText.substring(hit.ruleStart, hit.ruleEnd)).isEqualTo("تخفیف")
        assertThat(pack.family("marketing")!!.phrases.any { it.id == hit.phraseId }).isTrue()
    }

    @Test
    fun hitsAreSortedByPositionAndTheStructuralHitComesLast() {
        val a = analyse("کافه و رستوران جدید و حراج", sender = "30001234")
        val hits = a.families.getValue("marketing")
        assertThat(hits.last().isStructural).isTrue()
        val real = hits.filter { !it.isStructural }
        assertThat(real.map { it.ruleStart }).isInOrder()
        assertThat(real.map { it.text }).containsAtLeast("حراج", "کافه", "رستوران")
    }

    @Test
    fun protectClassAndHeaderConditions() {
        assertThat(analyse("قبض 12345678 شما صادر شد").protectClass).isEqualTo("service")
        assertThat(analyse("قبض شما صادر شد").protectClass).isNull()
        assertThat(analyse("سلام", contact = true).protectClass).isEqualTo("contact")
        assertThat(analyse("سلام", code = IranCodeSignal.CODE).protectClass).isEqualTo("code")
        assertThat(analyse("سلام", code = IranCodeSignal.HANDOVER).protectClass).isNull()
        assertThat(analyse("سلام", contact = true, code = IranCodeSignal.CODE).protectClass).isEqualTo("code")
        assertThat(analyse("قبض 12345678 شما صادر شد", contact = true).protectClass).isEqualTo("contact")
        assertThat(analyse("موجودی: 5,000 ریال. قبض 123456").protectClass).isEqualTo("bank")
        assertThat(IranAnalyser.PROTECT_ORDER)
            .containsExactly("code", "contact", "missedcall", "bank", "order", "public-safety", "service")
            .inOrder()
    }

    @Test
    fun numberNeedReadsOnlyTheSameLineWithinTheReach() {
        assertThat(analyse("قبض 123456").protectClass).isEqualTo("service")
        assertThat(analyse("قبض شما\n123456").protectClass).isNull()
        assertThat(analyse("قبض " + "ا".repeat(45) + " 123456").protectClass).isNull()
        assertThat(analyse("قبض 50 تومان").protectClass).isEqualTo("service")
        assertThat(analyse("قبض 12").protectClass).isNull()
    }

    @Test
    fun amountNeedForms() {
        assertThat(analyse("برداشت از حساب 20,000").protectClass).isEqualTo("bank")
        assertThat(analyse("برداشت از حساب 20 تومان").protectClass).isEqualTo("bank")
        assertThat(analyse("برداشت از حساب -20").protectClass).isEqualTo("bank")
        assertThat(analyse("برداشت از حساب +20").protectClass).isEqualTo("bank")
        assertThat(analyse("برداشت از حساب 6037-0000-0000").protectClass).isNull()
        assertThat(analyse("برداشت از حساب 20000").protectClass).isNull()
        assertThat(analyse("برداشت از حساب 20,00").protectClass).isNull()
    }

    @Test
    fun withListNeedsOneOfThePhrasesAnywhere() {
        assertThat(analyse("واریز مبلغ 5,000 ریال انجام شد").protectClass).isNull()
        assertThat(analyse("شماره پیگیری 123456. واریز مبلغ 5,000 ریال انجام شد").protectClass).isEqualTo("order")
    }

    @Test
    fun headNeedLimitsTheStartOfTheMatch() {
        assertThat(analyse("همکاران گرامی").protectClass).isEqualTo("service")
        assertThat(analyse("*".repeat(41) + "همکاران گرامی").protectClass).isNull()
        assertThat(analyse("*".repeat(40) + "همکاران گرامی").protectClass).isEqualTo("service")
    }

    @Test
    fun brandSenderNeedAcceptsAnOpeningBrandName() {
        val text = "اعتبار شما رو به اتمام است"
        assertThat(analyse(text, sender = "Irancell").protectClass).isEqualTo("service")
        assertThat(analyse(text, sender = "30001234").protectClass).isNull()
        assertThat(analyse("ایرانسل: $text", sender = "30001234").protectClass).isEqualTo("service")
        assertThat(analyse("بانک ملی $text", sender = "30001234").protectClass).isEqualTo("service")
        assertThat(analyse("*بانک ملی* $text", sender = "30001234").protectClass).isEqualTo("service")
        assertThat(analyse("پیام: ایرانسل $text", sender = "30001234").protectClass).isNull()
        assertThat(analyse("روبیکا: $text", sender = "30001234").protectClass).isNull()
    }

    @Test
    fun notAfterNeedSuppressesAPlaceWord() {
        val cue = analyse("هفته دفاع مقدس").families.getValue("state-broadcast").filter { it.role == "cue" }
        assertThat(cue).isNotEmpty()
        assertThat(analyse("کارگاه در سالن شهدای ما").families).doesNotContainKey("state-broadcast")
        assertThat(analyse("شهدای ما " + "ا".repeat(30)).families).containsKey("state-broadcast")
        assertThat(analyse("سالن" + " ".repeat(30) + "شهدای ما").families).containsKey("state-broadcast")
    }

    @Test
    fun optOutFooterSignal() {
        assertThat(analyse("به ما خوش آمدید. لغو 11").optOutFooter).isTrue()
        assertThat(analyse("لغو۱۱").optOutFooter).isTrue()
        assertThat(analyse("ارسال عدد 1").optOutFooter).isTrue()
        assertThat(analyse("به ما خوش آمدید").optOutFooter).isFalse()
        assertThat(analyse("لغو سفارش").optOutFooter).isFalse()
    }

    @Test
    fun structuralHitOnlyForBulkAndLandline() {
        fun structural(sender: String) = analyse("کافه جدید", sender = sender).families["marketing"].orEmpty().any { it.isStructural }
        assertThat(structural("30001234")).isTrue()
        assertThat(structural("02122220000")).isTrue()
        assertThat(structural("+989000000001")).isFalse()
        assertThat(structural("Shop")).isFalse()
        assertThat(analyse("سلام", sender = "30001234").families).isEmpty()
    }

    @Test
    fun scamFamilyHeaderConditions() {
        assertThat(analyse("سهام عدالت شما https://example.com").families).containsKey("scam")
        assertThat(analyse("سهام عدالت شما").families).doesNotContainKey("scam")
        assertThat(analyse("سهام عدالت شما https://example.com", sender = "Shop").families).doesNotContainKey("scam")
    }

    @Test
    fun theBodyIsCappedAt1000Characters() {
        val a = analyse("ا".repeat(1000) + " حراج")
        assertThat(a.families).doesNotContainKey("marketing")
        assertThat(a.ruleText.length).isAtMost(1000)
        assertThat(analyse("ا".repeat(990) + " حراج").families).containsKey("marketing")
    }

    @Test
    fun oddInputsNeverThrow() {
        for (s in listOf("", "\u0000", "😀 حراج 😀", "حراج‏‎", "%".repeat(2000), "\n".repeat(50))) analyse(s)
        analyse("حراج", sender = "")
        analyse("حراج", sender = "   ")
    }

    @Test
    fun aDisabledFamilyNeverFires() {
        val off = IranPackMerge.merge(base, IranOverlay(switches = listOf(FamilySwitchRow("political", enabled = false))))
        assertThat(analyse("نامزد انتخابات").families).containsKey("political")
        assertThat(analyse("نامزد انتخابات", a = IranAnalyser(off)).families).doesNotContainKey("political")
    }

    @Test
    fun aUserPhraseInTheGamblingFamilyFiresAsAStrongHit() {
        val rows = listOf(OverlayRow("gambling", "x", "شرط~بندی", OverlayRow.ACTION_ADD))
        val withPhrase = IranPackMerge.merge(base, IranOverlay(rows = rows))
        val a = analyse("سایت شرط بندی جدید", a = IranAnalyser(withPhrase))
        assertThat(
            a.families
                .getValue("gambling")
                .single()
                .strength,
        ).isEqualTo(PackStrength.STRONG)
        val d = IranDecider.decide(a, withPhrase)
        assertThat(d.outcome).isEqualTo(PackOutcome.SPAM)
        assertThat(d.matchedRuleId).isEqualTo("ir:family:gambling")
        assertThat(analyse("سایت شرط بندی جدید").families).doesNotContainKey("gambling")
    }
}
