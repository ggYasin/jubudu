package app.jubudu

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Test
import java.io.File
import java.math.BigInteger

/**
 * The shared invented Persian corpus (`testdata/persian/corpus.jsonl`): schema,
 * id uniqueness and the same privacy rules as `scripts/ci/check_no_real_data.py`.
 * No classification assertions yet.
 */
class PersianCorpusTest {
    private val kinds = setOf("bank", "code", "spam", "missedcall", "personal", "other")
    private val idPattern = Regex("^[a-z0-9]+(-[a-z0-9]+)*$")
    private val mobile = Regex("(?<![0-9])(?:\\+98|0098|98|0)[\\s-]?9(?:[\\s-]?[0-9]){9}(?![0-9])")
    private val fakeMobileTail = Regex("^00000[0-9]{4}$")
    private val card = Regex("(?<![0-9])[0-9]{4}(?:[\\s-]?[0-9]{4}){3}(?![0-9])")
    private val iban = Regex("(?i)(?<![0-9A-Za-z])IR(?:\\s?[0-9]){24}(?![0-9])")
    private val urlHost = Regex("https?://([^/\\s:]+)", RegexOption.IGNORE_CASE)

    private val rows: List<JsonObject> by lazy {
        repoFile("testdata/persian/corpus.jsonl")
            .readLines()
            .filter { it.isNotBlank() }
            .map { Json.parseToJsonElement(it).jsonObject }
    }

    @Test
    fun `corpus has all rows`() {
        assertThat(rows.size).isEqualTo(96)
    }

    @Test
    fun `every row follows the schema`() {
        for (row in rows) {
            val id = (row["id"] as? JsonPrimitive)?.content
            assertWithMessage("id of $row").that(id).isNotNull()
            assertWithMessage("id format $id").that(idPattern.matches(id!!)).isTrue()
            assertWithMessage("keys of $id")
                .that(row.keys)
                .containsExactly("id", "kind", "sender", "body", "expect", "note")
            assertWithMessage("kind of $id").that(string(row, "kind")).isIn(kinds)
            assertWithMessage("sender of $id").that(string(row, "sender")).isNotEmpty()
            assertWithMessage("body of $id").that(string(row, "body")).isNotEmpty()
            assertWithMessage("note of $id").that(string(row, "note")).isNotEmpty()
            assertWithMessage("expect of $id is an object").that(row["expect"] is JsonObject).isTrue()
        }
    }

    @Test
    fun `ids are unique`() {
        val ids = rows.map { string(it, "id") }
        assertThat(ids).containsNoDuplicates()
    }

    @Test
    fun `every row passes the privacy rules`() {
        val allowed = allowedValues()
        for (row in rows) {
            val id = string(row, "id")
            // Sender and body, plus the expectations (they may repeat numbers).
            val text = normalizeDigits(string(row, "sender") + "\n" + string(row, "body") + "\n" + row["expect"].toString())
            for (m in mobile.findAll(text)) {
                val v = squash(m.value)
                assertWithMessage("real-looking mobile number in $id")
                    .that(fakeMobileTail.matches(v.takeLast(9)) || v in allowed)
                    .isTrue()
            }
            for (m in card.findAll(text)) {
                val v = squash(m.value)
                assertWithMessage("Luhn-valid card number in $id").that(luhnOk(v) && v !in allowed).isFalse()
            }
            for (m in iban.findAll(text)) {
                val v = squash(m.value)
                assertWithMessage("mod-97-valid IBAN in $id").that(ibanOk(v) && v !in allowed).isFalse()
            }
            for (m in urlHost.findAll(text)) {
                val host = m.groupValues[1].lowercase()
                assertWithMessage("link host in $id").that(host == "example.com" || host.endsWith(".example.com")).isTrue()
            }
        }
    }

    private fun string(
        row: JsonObject,
        key: String,
    ): String = (row[key] as JsonPrimitive).content

    private fun allowedValues(): Set<String> =
        repoFile("testdata/allowed-numbers.txt")
            .readLines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .map { it.substringBefore(' ') }
            .toSet()

    private fun squash(value: String): String = value.replace(Regex("[\\s-]"), "").uppercase()

    private fun normalizeDigits(text: String): String {
        val out = StringBuilder(text.length)
        for (c in text) {
            out.append(
                when (c) {
                    in '\u06F0'..'\u06F9' -> '0' + (c - '\u06F0')
                    in '\u0660'..'\u0669' -> '0' + (c - '\u0660')
                    else -> c
                },
            )
        }
        return out.toString()
    }

    private fun luhnOk(digits: String): Boolean {
        var total = 0
        digits.reversed().forEachIndexed { i, c ->
            var d = c - '0'
            if (i % 2 == 1) {
                d *= 2
                if (d > 9) d -= 9
            }
            total += d
        }
        return total % 10 == 0
    }

    private fun ibanOk(iban: String): Boolean {
        val moved = iban.substring(4) + iban.substring(0, 4)
        val num = moved.map { Character.digit(it, 36).toString() }.joinToString("")
        return BigInteger(num).mod(BigInteger.valueOf(97)) == BigInteger.ONE
    }

    private fun repoFile(repoRelativePath: String): File =
        sequenceOf(File(repoRelativePath), File("..", repoRelativePath))
            .first(File::exists)
}
