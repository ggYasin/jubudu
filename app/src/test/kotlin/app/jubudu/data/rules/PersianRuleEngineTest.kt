package app.jubudu.data.rules

import app.jubudu.domain.model.Category
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Rules written in one letter form match bodies written in another; shown text keeps its own form. */
class PersianRuleEngineTest {
    private val engine = RuleEngine()

    private fun rule(
        match: RuleMatch,
        action: RuleAction = RuleAction(category = "important"),
    ) = RuleDefinition(id = "r", name = "r", priority = 1, match = match, action = action)

    @Test
    fun `persian pattern matches arabic yeh and kaf in the body`() {
        val rules = listOf(rule(RuleMatch(bodyPattern = "کد ورود شما")))
        // Arabic kaf (U+0643) in the body, Persian kaf (U+06A9) in the pattern.
        assertThat(engine.evaluate(rules, "S", "كد ورود شما: 123")).isNotNull()
        val yeh = listOf(rule(RuleMatch(bodyPattern = "رمز یکبار مصرف")))
        // Arabic yeh (U+064A) and alef maksura (U+0649) in the body.
        assertThat(engine.evaluate(yeh, "S", "رمز يكبار مصرف")).isNotNull()
        assertThat(engine.evaluate(yeh, "S", "رمز ىكبار مصرف")).isNotNull()
    }

    @Test
    fun `arabic letters in the pattern match persian letters in the body`() {
        val rules = listOf(rule(RuleMatch(bodyPattern = "كد ورود")))
        assertThat(engine.evaluate(rules, "S", "کد ورود")).isNotNull()
    }

    @Test
    fun `zwnj in the body is a space and pattern spelling does not matter`() {
        val rules = listOf(rule(RuleMatch(bodyPattern = "می خواهید")))
        assertThat(engine.evaluate(rules, "S", "می‌خواهید")).isNotNull()
        val zwnjRule = listOf(rule(RuleMatch(bodyPattern = "می‌خواهید")))
        assertThat(engine.evaluate(zwnjRule, "S", "می خواهید")).isNotNull()
    }

    @Test
    fun `digit class matches persian digits`() {
        val rules = listOf(rule(RuleMatch(bodyPattern = "کد: ([0-9]{4})")))
        assertThat(engine.evaluate(rules, "S", "کد: ۱۲۳۴")).isNotNull()
        assertThat(engine.evaluate(rules, "S", "کد: ١٢٣٤")).isNotNull()
    }

    @Test
    fun `must contain and must not contain fold letter forms`() {
        val rules = listOf(rule(RuleMatch(bodyMustContain = listOf("کد"), bodyMustNotContain = listOf("تبلیغ"))))
        assertThat(engine.evaluate(rules, "S", "كد شما")).isNotNull()
        assertThat(engine.evaluate(rules, "S", "كد شما تبليغ")).isNull()
    }

    @Test
    fun `text extract is cut from the original body, otp code stays ascii`() {
        val rules =
            listOf(
                rule(
                    RuleMatch(bodyPattern = "کد ورود: ([0-9]+) فروشگاه ([^ ]+)"),
                    RuleAction(
                        category = "otp",
                        extract = mapOf("otp_code" to "\$1", "shop" to "\$2", "note" to "\$1"),
                    ),
                ),
            )
        // Arabic kaf in the shop name must survive; Persian digits in the code are folded for otp_code only.
        val body = "کد ورود: ۱۲۳۴۵۶ فروشگاه كتاب"
        val result = engine.evaluate(rules, "S", body)!!
        assertThat(result.category).isEqualTo(Category.OTP)
        assertThat(result.extracted["otp_code"]).isEqualTo("123456")
        assertThat(result.extracted["shop"]).isEqualTo("كتاب")
        // A shown text extract of digits keeps the digits the message used.
        assertThat(result.extracted["note"]).isEqualTo("۱۲۳۴۵۶")
    }

    @Test
    fun `text extract maps back across removed characters`() {
        val rules =
            listOf(
                rule(
                    RuleMatch(bodyPattern = "نام: ([^ ]+ [^ ]+)"),
                    RuleAction(category = "important", extract = mapOf("name" to "\$1")),
                ),
            )
        // ZWNJ became a space; the original slice keeps the ZWNJ and the direction mark is not in the group.
        val body = "‏نام: علی‌رضا"
        val result = engine.evaluate(rules, "S", body)!!
        assertThat(result.extracted["name"]).isEqualTo("علی‌رضا")
    }

    @Test
    fun `sender pattern sees folded digits and no direction marks`() {
        val rules = listOf(rule(RuleMatch(senderPattern = "^98200035$")))
        assertThat(engine.evaluate(rules, "‎۹۸۲۰۰۰۳۵", "x")).isNotNull()
    }
}
