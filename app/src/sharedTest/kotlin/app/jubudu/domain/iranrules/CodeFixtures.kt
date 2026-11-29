package app.jubudu.domain.iranrules

import app.jubudu.domain.text.PersianText
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The invented fixtures of the code extractor (`testdata/persian/codes/fixtures.jsonl`) and their check. Shared by
 * the JVM test and the instrumented test (the file `app/src/sharedTest/...` is a source root of both), so the device
 * runs exactly the checks of the JVM.
 */
object CodeFixtures {
    /** One line of the file. Exactly one of [expectCode] and [expectNone] is set. */
    data class Fixture(
        val id: String,
        val sender: String,
        val body: String,
        val expectCode: String?,
        val expectKind: String?,
        val expectStep: String?,
        val expectNone: String?,
        val expectVeto: String?,
        val rules: List<String>,
        val neverRetrieveCodes: Boolean,
    )

    fun parse(text: String): List<Fixture> =
        text.lines().filter { it.isNotBlank() }.map { line ->
            val o = Json.parseToJsonElement(line).jsonObject
            val e = o.getValue("expect").jsonObject
            Fixture(
                id = o.str("id")!!,
                sender = o.str("sender")!!,
                body = o.str("body")!!,
                expectCode = e.str("code"),
                expectKind = e.str("kind"),
                expectStep = e.str("step"),
                expectNone = e.str("none"),
                expectVeto = e.str("veto"),
                rules = (o.getValue("rules") as JsonArray).map { it.jsonPrimitive.content },
                neverRetrieveCodes = flag(o),
            )
        }

    private fun flag(o: JsonObject): Boolean {
        val flags = o["flags"] as? JsonObject ?: return false
        return (flags["neverRetrieveCodes"] as? JsonPrimitive)?.boolean ?: false
    }

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.content

    /** Null when the extractor gives the expected outcome for [f], otherwise a one-line description of the difference. */
    fun check(
        extractor: CodeExtractor,
        f: Fixture,
    ): String? {
        val r = extractor.extract(f.body, f.sender, CodeFlags(neverRetrieveCodes = f.neverRetrieveCodes))
        if (f.expectCode != null) {
            if (r !is CodeResult.Code) return "${f.id}: expected code ${f.expectCode}, got $r"
            if (r.value != f.expectCode) return "${f.id}: expected code ${f.expectCode}, got ${r.value}"
            if (r.kind.name.lowercase() != f.expectKind) return "${f.id}: expected kind ${f.expectKind}, got ${r.kind}"
            if (f.expectStep != null && r.step.name != f.expectStep) return "${f.id}: expected step ${f.expectStep}, got ${r.step}"
            if (r.start < 0 || r.endExclusive > f.body.length || r.start >= r.endExclusive) return "${f.id}: bad offsets $r"
            val shown = PersianText.normalizeText(f.body.substring(r.start, r.endExclusive)).replace(" ", "").replace("-", "")
            if (shown != r.value) return "${f.id}: original span '${f.body.substring(r.start, r.endExclusive)}' does not show ${r.value}"
        } else {
            if (r !is CodeResult.None) return "${f.id}: expected no code (${f.expectNone}), got $r"
            if (r.reason.name != f.expectNone) return "${f.id}: expected no code ${f.expectNone}, got ${r.reason}"
            if (f.expectVeto != null && r.vetoFile != f.expectVeto) return "${f.id}: expected veto ${f.expectVeto}, got ${r.vetoFile}"
        }
        return null
    }
}
