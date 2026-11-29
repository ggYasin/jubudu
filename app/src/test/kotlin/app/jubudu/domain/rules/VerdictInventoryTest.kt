package app.jubudu.domain.rules

import app.jubudu.data.db.MessageEntity
import app.jubudu.data.rules.RuleAction
import app.jubudu.data.rules.RuleDefinition
import app.jubudu.domain.categorizer.MessageCategorizer
import app.jubudu.domain.model.Category
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.util.concurrent.TimeUnit

/** Pure membership rules of the two inventories (F11, F23), the masking and the export formats. Synthetic data. */
class VerdictInventoryTest {
    @get:Rule
    val timeout: Timeout = Timeout(30, TimeUnit.SECONDS)

    private fun msg(
        id: Long,
        choice: Category?,
        matched: String?,
        body: String = "Sale 50% off at JUNKCO call 0123456789 now",
        sender: String = "VM-JUNKCO-S",
    ) = MessageEntity(
        id = id,
        threadId = 1,
        sender = sender,
        normalizedSender = sender,
        body = body,
        timestamp = 1_000L * id,
        category = choice ?: Category.PROMOTIONAL,
        matchedRuleId = matched,
        userCategory = choice,
    )

    private fun rule(
        id: String,
        category: String,
        name: String? = "Rule $id",
    ) = RuleDefinition(id = id, name = name, action = RuleAction(category = category))

    private val spamRule = rule("r-spam", "spam")
    private val promoRule = rule("r-promo", "promotional")

    private fun build(
        vararg m: MessageEntity,
        user: List<RuleDefinition> = emptyList(),
        builtin: List<RuleDefinition> = listOf(spamRule, promoRule),
    ) = VerdictInventory.build(m.toList(), user, builtin)

    @Test
    fun `marked spam is listed only when the classifier result is not spam`() {
        val inv =
            build(
                msg(1, Category.SPAM, null),
                msg(2, Category.SPAM, "gone-rule"),
                msg(3, Category.SPAM, MessageCategorizer.STAGE_CODE),
                msg(4, Category.SPAM, "r-promo"),
                msg(5, Category.SPAM, "r-spam"),
                msg(6, Category.SPAM, MessageCategorizer.STAGE_SCAM),
                msg(7, Category.SPAM, MessageCategorizer.STAGE_INVARIANT),
            )
        assertThat(inv.markedSpamNoRule.map { it.message.id }).containsExactly(1L, 2L, 3L, 4L, 7L)
        assertThat(inv.markedNotSpamRuleMatched).isEmpty()
    }

    @Test
    fun `marked not spam is listed only when a spam rule or the scam stage matched`() {
        val inv =
            build(
                msg(1, Category.PROMOTIONAL, "r-spam"),
                msg(2, Category.IMPORTANT, MessageCategorizer.STAGE_SCAM),
                msg(3, Category.PROMOTIONAL, "r-promo"),
                msg(4, Category.PROMOTIONAL, "gone-rule"),
                msg(5, Category.PROMOTIONAL, null),
                msg(6, null, "r-spam"),
            )
        assertThat(inv.markedNotSpamRuleMatched.map { it.message.id }).containsExactly(1L, 2L)
        assertThat(inv.markedNotSpamRuleMatched.first { it.message.id == 1L }.rule!!.id).isEqualTo("r-spam")
        assertThat(inv.markedNotSpamRuleMatched.first { it.message.id == 2L }.rule).isNull()
        assertThat(inv.markedSpamNoRule).isEmpty()
    }

    @Test
    fun `membership follows the rule set it is built against`() {
        val m = msg(1, Category.PROMOTIONAL, "r-spam")
        assertThat(build(m).markedNotSpamRuleMatched).hasSize(1)
        assertThat(build(m, builtin = listOf(promoRule)).markedNotSpamRuleMatched).isEmpty()
        val asPromo = build(m, builtin = listOf(rule("r-spam", "promotional")))
        assertThat(asPromo.markedNotSpamRuleMatched).isEmpty()
    }

    @Test
    fun `a user rule owns its id over a built-in one`() {
        val m = msg(1, Category.PROMOTIONAL, "r-spam")
        val inv = build(m, user = listOf(rule("r-spam", "important")))
        assertThat(inv.markedNotSpamRuleMatched).isEmpty()
    }

    @Test
    fun `masking replaces every digit and cuts links to their host`() {
        assertThat(VerdictExporter.mask("code 482913 and 0123456789")).isEqualTo("code 000000 and 0000000000")
        assertThat(VerdictExporter.mask("open https://evil.example.com/a/b?x=1 now")).isEqualTo("open evil.example.com now")
        assertThat(VerdictExporter.mask("go www.site9.org/x")).isEqualTo("go site0.org")
        // Persian and Arabic-Indic digits too.
        assertThat(VerdictExporter.mask("۱۲ ١٢")).isEqualTo("00 00")
    }

    private val userRule = rule("user:1", "spam", "My rule")

    @Test
    fun `text export has date, sender, body and the rule, masks on request and appends rules`() {
        val inv =
            build(
                msg(1, Category.PROMOTIONAL, "r-spam", body = "Pay 4500 at https://x.example.net/p"),
                user = listOf(userRule),
            )
        val plain =
            VerdictExporter.toText(
                VerdictKind.MARKED_NOT_SPAM_RULE_MATCHED,
                inv.markedNotSpamRuleMatched,
                VerdictExportOptions(),
                inv.userRules,
            ) { "D$it" }
        assertThat(plain).contains("D1000 | VM-JUNKCO-S")
        assertThat(plain).contains("Rule: Rule r-spam (r-spam)")
        assertThat(plain).contains("Pay 4500 at https://x.example.net/p")
        assertThat(plain).doesNotContain("My rule")

        val full =
            VerdictExporter.toText(
                VerdictKind.MARKED_NOT_SPAM_RULE_MATCHED,
                inv.markedNotSpamRuleMatched,
                VerdictExportOptions(includeRules = true, maskDigits = true),
                inv.userRules,
            ) { "D$it" }
        assertThat(full).contains("Pay 0000 at x.example.net")
        assertThat(full).contains("My rule")
        assertThat(full).contains("r-spam: Rule r-spam")
    }

    @Test
    fun `json export carries raw timestamps, the rule and optional rules`() {
        val inv = build(msg(1, Category.PROMOTIONAL, "r-spam", body = "Pay 4500"), user = listOf(userRule))
        val json =
            VerdictExporter.toJson(
                VerdictKind.MARKED_NOT_SPAM_RULE_MATCHED,
                inv.markedNotSpamRuleMatched,
                VerdictExportOptions(includeRules = true, maskDigits = true),
                inv.userRules,
            )
        val doc = kotlinx.serialization.json.Json.parseToJsonElement(json) as kotlinx.serialization.json.JsonObject
        assertThat(doc["kind"].toString()).isEqualTo("\"marked_not_spam_rule_matched\"")
        assertThat(json).contains("\"timestamp\": 1000")
        assertThat(json).contains("Pay 0000")
        assertThat(json).contains("\"matchedBuiltinRules\"")
        assertThat(json).contains("\"userRules\"")
        val bare =
            VerdictExporter.toJson(
                VerdictKind.MARKED_NOT_SPAM_RULE_MATCHED,
                inv.markedNotSpamRuleMatched,
                VerdictExportOptions(),
                inv.userRules,
            )
        assertThat(bare).doesNotContain("userRules")
    }
}
