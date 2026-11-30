package app.jubudu.domain.categorizer

import app.jubudu.data.repository.SenderNormalizer
import app.jubudu.data.rules.RuleEngine
import app.jubudu.domain.iranrules.CodeFixtures
import app.jubudu.domain.iranrules.CodeKind
import app.jubudu.domain.iranrules.CodeResult
import app.jubudu.domain.iranrules.IranDecisionFixtures
import app.jubudu.domain.iranrules.IranInput
import app.jubudu.domain.iranrules.IranPackTestSupport
import app.jubudu.domain.iranrules.IranRegion
import app.jubudu.domain.iranrules.IranRelationshipIndex
import app.jubudu.domain.iranrules.IranRuntime
import app.jubudu.domain.iranrules.IranSettings
import app.jubudu.domain.model.Category
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/** The Iranian pack through the REAL categorizer path (stage order, mapping, ids), on the invented fixtures. */
class IranCategorizerIntegrationTest {
    private val pack = IranDecisionFixtures.pack(IranPackTestSupport.repoFile("app/src/main/assets/rules/iran/pack.json").readText())
    private val decisions =
        IranDecisionFixtures.parse(IranPackTestSupport.repoFile("testdata/persian/spam/${IranDecisionFixtures.FILE}").readText())
    private val codes = CodeFixtures.parse(IranPackTestSupport.repoFile("testdata/persian/codes/fixtures.jsonl").readText())

    private fun categorizer(contact: Boolean = false) =
        MessageCategorizer(ruleEngine = RuleEngine(), senderIdLookup = { null }, contactLookup = { contact })

    private fun input(
        index: IranRelationshipIndex,
        sender: String,
        timestamp: Long,
        arrival: Boolean,
        settings: Map<String, String> = emptyMap(),
    ) = IranInput(
        runtime = IranRuntime(pack, index, IranSettings.of(pack, settings)),
        senderKey = SenderNormalizer.normalize(sender, null),
        timestampMs = timestamp,
        arrival = arrival,
    )

    private fun run(
        f: IranDecisionFixtures.Fixture,
        index: IranRelationshipIndex = IranRelationshipIndex(),
        timestamp: Long = 1_000L,
        arrival: Boolean = false,
    ) = categorizer(f.contact).categorize(
        f.sender,
        f.body,
        emptyList(),
        emptyList(),
        iran = input(index, f.sender, timestamp, arrival, f.settings),
    )

    /** The categorizer finds the code itself, so a fixture whose injected code signal the extractor does not reproduce is left out. */
    private fun codeAgrees(f: IranDecisionFixtures.Fixture): Boolean {
        val found = pack.codeExtractor!!.extract(f.body, f.sender) as? CodeResult.Code
        val seen =
            when (found?.kind) {
                CodeKind.CODE -> "code"
                CodeKind.HANDOVER -> "handover"
                null -> "none"
            }
        return seen == f.code
    }

    private fun eligible(f: IranDecisionFixtures.Fixture) =
        f.spamOverride == "NONE" && f.level == "NORMAL" && f.userRule == null && codeAgrees(f)

    private fun categoryOf(expect: String): Set<Category> =
        when (expect) {
            "SPAM" -> setOf(Category.SPAM)
            "PROMO" -> setOf(Category.PROMOTIONAL)
            else -> Category.entries.toSet() - setOf(Category.SPAM, Category.PROMOTIONAL)
        }

    private fun indexFor(f: IranDecisionFixtures.Fixture) =
        IranRelationshipIndex().also { if (f.relationship) it.record(listOf("s:" + IranDecisionFixtures.senderKey(f.sender)), 0L) }

    @Test
    fun `decision fixtures give the expected category and stored id through the categorizer`() {
        val failures = ArrayList<String>()
        var checked = 0
        for (f in decisions.filter(::eligible)) {
            val r = run(f, indexFor(f))
            checked++
            val okCategory = r.category in categoryOf(f.expect)
            val okId = f.expect == "OK" || r.matchedRuleId == f.expectId
            if (!okCategory || !okId) failures.add("${f.id}: expected ${f.expect} ${f.expectId}, got ${r.category} ${r.matchedRuleId}")
        }
        assertThat(checked).isAtLeast(100)
        assertWithMessage(failures.take(20).joinToString("\n")).that(failures).isEmpty()
    }

    @Test
    fun `an OK verdict of a protected message is not left in Unknown`() {
        val protectedOnes = decisions.filter { eligible(it) && it.expect == "OK" && it.expectId?.startsWith("ir:protect:") == true }
        assertThat(protectedOnes).isNotEmpty()
        for (f in protectedOnes) {
            val r = run(f, indexFor(f))
            assertWithMessage(f.id).that(r.category).isNotEqualTo(Category.UNKNOWN)
        }
    }

    @Test
    fun `code fixtures give an OTP with the code, handover codes never do`() {
        var checked = 0
        for (f in codes.filter { it.expectCode != null && !it.neverRetrieveCodes }) {
            val r =
                categorizer().categorize(
                    f.sender,
                    f.body,
                    emptyList(),
                    emptyList(),
                    iran = input(IranRelationshipIndex(), f.sender, 1_000L, false),
                )
            checked++
            if (f.expectKind == "handover") {
                assertWithMessage(f.id).that(r.category).isNotEqualTo(Category.OTP)
                assertWithMessage(f.id).that(r.extracted[MessageCategorizer.EXTRACT_HANDOVER_CODE]).isEqualTo(f.expectCode)
            } else {
                assertWithMessage(f.id).that(r.category).isEqualTo(Category.OTP)
                assertWithMessage(f.id).that(r.extracted[MessageCategorizer.EXTRACT_OTP_CODE]).isEqualTo(f.expectCode)
            }
        }
        assertThat(checked).isAtLeast(40)
    }

    @Test
    fun `a message without a code in Persian is not an OTP by the generic six-digit fallback`() {
        val r = run(decisions.first { eligible(it) && it.expect == "SPAM" }.copy0(body = "تخفیف ویژه 123456"))
        assertThat(r.category).isNotEqualTo(Category.OTP)
    }

    @Test
    fun `relationship evidence only counts when it is earlier than the message`() {
        val index = IranRelationshipIndex()
        index.record(listOf("s:abc"), 100L)
        assertThat(index.lookup(listOf("s:abc"), 50L, history = false).present).isFalse()
        assertThat(index.lookup(listOf("s:abc"), 100L, history = false).present).isFalse()
        assertThat(index.lookup(listOf("s:abc"), 150L, history = false).present).isTrue()
        assertThat(index.lookup(listOf("s:abc"), 50L, history = true).present).isTrue()
        index.record(listOf("s:abc"), 20L)
        assertThat(index.lookup(listOf("s:abc"), 50L, history = false).since).isEqualTo(20L)
    }

    @Test
    fun `a relationship changes the outcome only for messages after the evidence`() {
        val withRel = decisions.filter { eligible(it) && it.relationship }
        var differing = 0
        for (f in withRel) {
            val key = "s:" + IranDecisionFixtures.senderKey(f.sender)
            val none = run(f, IranRelationshipIndex(), timestamp = 1_000L, arrival = true)
            val before = IranRelationshipIndex().also { it.record(listOf(key), 5_000L) }
            val after = IranRelationshipIndex().also { it.record(listOf(key), 500L) }
            assertWithMessage(f.id).that(run(f, before, 1_000L, true).category).isEqualTo(none.category)
            val seen = run(f, after, 1_000L, true)
            assertThat(seen.category in categoryOf(f.expect)).isTrue()
            if (seen.category != none.category) differing++
        }
        assertThat(differing).isAtLeast(1)
    }

    @Test
    fun `a reply is evidence and a bare opt-out reply is not`() {
        val index = IranRelationshipIndex()
        assertThat(index.recordSent("k1", "لغو", 1L)).isFalse()
        assertThat(index.recordSent("k1", "STOP", 1L)).isFalse()
        assertThat(index.recordSent("k1", "123", 1L)).isFalse()
        assertThat(index.recordSent("k1", "سلام، ممنون از اطلاعات", 2L)).isTrue()
        assertThat(index.lookup(listOf("s:k1"), 10L, history = false).present).isTrue()
    }

    @Test
    fun `without the pack the categorizer behaves as before`() {
        val f = decisions.first { eligible(it) && it.expect == "SPAM" }
        val generic = categorizer().categorize(f.sender, f.body, emptyList(), emptyList(), iran = null)
        assertThat(generic.category).isEqualTo(Category.UNKNOWN)
        assertThat(generic.matchedRuleId).isEqualTo(MessageCategorizer.STAGE_NONE)
    }

    @Test
    fun `the pack applies by region or by Persian text`() {
        assertThat(IranRegion.applies("IR", "hello")).isTrue()
        assertThat(IranRegion.applies("in", "سلام")).isTrue()
        assertThat(IranRegion.applies("IN", "hello")).isFalse()
        assertThat(IranRegion.applies(null, null)).isFalse()
    }

    private fun IranDecisionFixtures.Fixture.copy0(body: String) =
        IranDecisionFixtures.Fixture(
            id = id,
            sender = sender,
            contact = contact,
            body = body,
            expect = expect,
            step = step,
        )
}
