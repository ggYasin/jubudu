package app.jubudu.data.rules

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import org.junit.Test
import java.io.File

/** `body_must_not_match` / `sender_must_not_match`: engine, JSON compatibility, export/import, importer policy. */
class NegativeRegexRulesTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun rule(match: RuleMatch) =
        RuleDefinition(
            id = "r",
            name = "r",
            priority = 1,
            match = match,
            action = RuleAction(category = "important"),
        )

    // Engine.

    @Test
    fun `rule matches when no negative pattern is found`() {
        val r = rule(RuleMatch(bodyPattern = "debited", bodyMustNotMatch = listOf("reversed|refund")))
        assertThat(RuleEngine().evaluate(listOf(r), "S", "Rs 5 debited")).isNotNull()
    }

    @Test
    fun `rule does not match when a body negative pattern is found`() {
        val r = rule(RuleMatch(bodyPattern = "debited", bodyMustNotMatch = listOf("(?i)REVERSED|refund")))
        assertThat(RuleEngine().evaluate(listOf(r), "S", "Rs 5 debited, reversed")).isNull()
    }

    @Test
    fun `any one of several negative patterns vetoes the rule`() {
        val r = rule(RuleMatch(bodyPattern = "debited", bodyMustNotMatch = listOf("zzz", "refund")))
        assertThat(RuleEngine().evaluate(listOf(r), "S", "debited refund")).isNull()
    }

    @Test
    fun `sender negative pattern vetoes the rule`() {
        val r = rule(RuleMatch(bodyPattern = "debited", senderMustNotMatch = listOf("^AD-")))
        assertThat(RuleEngine().evaluate(listOf(r), "AD-BANK", "debited")).isNull()
        assertThat(RuleEngine().evaluate(listOf(r), "VM-BANK", "debited")).isNotNull()
    }

    @Test
    fun `negative-only rule works without a positive pattern`() {
        val r = rule(RuleMatch(senderPattern = "BANK", bodyMustNotMatch = listOf("otp")))
        assertThat(RuleEngine().evaluate(listOf(r), "BANK", "hello")).isNotNull()
        assertThat(RuleEngine().evaluate(listOf(r), "BANK", "your otp")).isNull()
    }

    @Test
    fun `invalid negative pattern skips the rule and logs`() {
        val logs = mutableListOf<String>()
        val r = rule(RuleMatch(bodyPattern = "debited", bodyMustNotMatch = listOf("([")))
        assertThat(RuleEngine(log = logs::add).evaluate(listOf(r), "S", "debited")).isNull()
        assertThat(logs.single()).contains("invalid regex")
        val s = rule(RuleMatch(bodyPattern = "debited", senderMustNotMatch = listOf("(?<=a")))
        assertThat(RuleEngine(log = logs::add).evaluate(listOf(s), "S", "debited")).isNull()
        assertThat(logs).hasSize(2)
    }

    @Test
    fun `persian negative pattern matches other letter forms`() {
        // Pattern written with Persian kaf and yeh; body uses Arabic kaf (U+0643) and yeh (U+064A).
        val r = rule(RuleMatch(bodyPattern = "کد", bodyMustNotMatch = listOf("رمز یکبار")))
        assertThat(RuleEngine().evaluate(listOf(r), "S", "كد رمز يكبار")).isNull()
        // Pattern written in Arabic letters, body in Persian letters.
        val arabic = rule(RuleMatch(bodyPattern = "کد", bodyMustNotMatch = listOf("رمز يكبار")))
        assertThat(RuleEngine().evaluate(listOf(arabic), "S", "کد رمز یکبار")).isNull()
        assertThat(RuleEngine().evaluate(listOf(arabic), "S", "کد ورود")).isNotNull()
    }

    @Test
    fun `persian digits in the body are seen by an ASCII digit negative pattern`() {
        val r = rule(RuleMatch(bodyPattern = "کد", bodyMustNotMatch = listOf("(?<![0-9])12345(?![0-9])")))
        assertThat(RuleEngine().evaluate(listOf(r), "S", "کد ۱۲۳۴۵")).isNull()
    }

    @Test
    fun `negative patterns count against the evaluation budget`() {
        var now = 0L
        val logs = mutableListOf<String>()
        val engine = RuleEngine(log = logs::add, evaluationBudgetNanos = 100, nanoTime = { now.also { now += 1000 } })
        val slow = rule(RuleMatch(bodyPattern = "x", bodyMustNotMatch = listOf("y"))).copy(id = "slow", priority = 9)
        val later = rule(RuleMatch(bodyPattern = "x")).copy(id = "later", priority = 1)
        assertThat(engine.evaluate(listOf(slow, later), "S", "x y")).isNull()
        assertThat(logs.single()).contains("budget exceeded after rule 'slow'")
    }

    // JSON and round trips.

    @Test
    fun `document without the new fields still parses with empty lists`() {
        val text = """{"version":"1.0","rules":[{"id":"a","match":{"body_pattern":"x"},"action":{"category":"spam"}}]}"""
        val document = json.decodeFromString(RuleDocument.serializer(), text)
        val match = document.rules.single().match
        assertThat(match.bodyMustNotMatch).isEmpty()
        assertThat(match.senderMustNotMatch).isEmpty()
    }

    @Test
    fun `json field names are body_must_not_match and sender_must_not_match`() {
        val text = """{"id":"a","match":{"body_must_not_match":["b"],"sender_must_not_match":["s"]},"action":{"category":"spam"}}"""
        val match = json.decodeFromString(RuleDefinition.serializer(), text).match
        assertThat(match.bodyMustNotMatch).containsExactly("b")
        assertThat(match.senderMustNotMatch).containsExactly("s")
    }

    @Test
    fun `export then import carries the negative patterns`() {
        val original = rule(RuleMatch(bodyPattern = "x", bodyMustNotMatch = listOf("a", "کد"), senderMustNotMatch = listOf("^AD")))
        val exported = RuleExporter(json).export(listOf(original.toEntity(json, RuleSources.USER)))
        assertThat(exported).contains("body_must_not_match")
        val back = RuleImporter(json).import(exported).single().toDefinition(json)!!
        assertThat(back.match).isEqualTo(original.match)
    }

    // Importer.

    private fun doc(match: String) = """{"version":"1.0","rules":[{"id":"n","match":$match,"action":{"category":"spam"}}]}"""

    @Test
    fun `importer applies the pattern limits to negative patterns`() {
        val huge = "a".repeat(RuleImporter.MAX_PATTERN_LENGTH + 1)
        val tooLong = runCatching { RuleImporter(json).import(doc("""{"body_must_not_match":["$huge"]}""")) }
        assertThat(tooLong.exceptionOrNull()).isInstanceOf(IllegalArgumentException::class.java)
        val wrapper = runCatching { RuleImporter(json).import(doc("""{"sender_must_not_match":[".*x"]}""")) }
        assertThat(wrapper.exceptionOrNull()).isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `importer caps the number of negative patterns per field`() {
        val ok = (1..RuleImporter.MAX_NEGATIVE_PATTERNS).joinToString(",") { "\"x$it\"" }
        assertThat(RuleImporter(json).import(doc("""{"body_must_not_match":[$ok],"sender_must_not_match":[$ok]}"""))).hasSize(1)
        val many = ok + ",\"one-more\""
        for (field in listOf("body_must_not_match", "sender_must_not_match")) {
            val e = runCatching { RuleImporter(json).import(doc("""{"$field":[$many]}""")) }.exceptionOrNull()
            assertThat(e).isInstanceOf(IllegalArgumentException::class.java)
            assertThat(e).hasMessageThat().contains("at most ${RuleImporter.MAX_NEGATIVE_PATTERNS}")
        }
    }

    @Test
    fun `patternProblem is the importer's own check`() {
        assertThat(RuleImporter.patternProblem("ok[0-9]")).isNull()
        assertThat(RuleImporter.patternProblem(".*x")).contains("must not start with")
        assertThat(RuleImporter.patternProblem("a".repeat(RuleImporter.MAX_PATTERN_LENGTH + 1))).contains("maximum")
    }

    @Test
    fun `importer returns policy warnings without rejecting the rule`() {
        val match =
            """{"body_pattern":"\\d+","body_must_not_match":["\\bfoo","(?<=a.*)b","\\p{IsArabic}"],"sender_must_not_match":["\\s"]}"""
        val result = RuleImporter(json).importWithWarnings(doc(match))
        assertThat(result.rows).hasSize(1)
        val text = result.warnings.joinToString("\n")
        assertThat(text).contains("body_pattern")
        assertThat(text).contains("\\b")
        assertThat(text).contains("unbounded lookbehind")
        assertThat(text).contains("IsArabic")
        assertThat(text).contains("sender_must_not_match")
    }

    @Test
    fun `a policy-clean document has no warnings`() {
        val match = """{"body_pattern":"(?<![0-9])[0-9]{5}(?![0-9])","body_must_not_match":["(?<=a.{0,5})b"]}"""
        assertThat(RuleImporter(json).importWithWarnings(doc(match)).warnings).isEmpty()
    }

    @Test
    fun `policy ignores escaped backslash and class contents`() {
        assertThat(RegexPolicy.violations("""\\d [؀-ۿ]+ (?<=[+*]x)y""")).isEmpty()
    }

    // Bundled Iran rules: policy violations are ERRORS.

    @Test
    fun `bundled iran rules follow the regex policy`() {
        val dir = listOf(File("../rules/iran"), File("rules/iran")).firstOrNull { it.isDirectory }
        checkNotNull(dir) { "rules/iran not found from ${File(".").absolutePath}" }
        val problems = mutableListOf<String>()
        // rules/iran/pack holds data files in another format (own build script): skipped, like the Python build.
        val files =
            dir
                .walkTopDown()
                .filter { it.isFile && it.extension == "json" }
                .filter { "pack" !in it.relativeTo(dir).path.split(File.separatorChar) }
        for (file in files) {
            val doc =
                try {
                    json.decodeFromString(RuleDocument.serializer(), file.readText())
                } catch (e: Exception) {
                    throw AssertionError("${file.path} is not a rules document: ${e.message}", e)
                }
            for (r in doc.rules) {
                val m = r.match
                val all = listOfNotNull(m.senderPattern, m.bodyPattern) + m.bodyMustNotMatch + m.senderMustNotMatch
                all.forEach { p -> RegexPolicy.violations(p).forEach { problems += "${file.name} ${r.id}: $it" } }
            }
        }
        assertThat(problems).isEmpty()
    }
}
