package app.jubudu.data.rules

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test
import java.io.File

/**
 * default_rules.json must be the union of the rule files under rules/ (ids and
 * definitions). Regenerate with scripts/build_default_rules.py. Brands, tables,
 * sender ids and guards are separate assets and are not part of the union.
 */
class BundledRulesUnionTest {
    private val json = Json

    private fun firstExisting(vararg paths: String): File =
        checkNotNull(paths.map(::File).firstOrNull { it.exists() }) { "none of ${paths.toList()} found" }

    private fun ruleFiles(): List<File> {
        val root = firstExisting("../rules", "rules")
        val excludedDirs = setOf("brands", "tables", "sender_ids")
        val excludedFiles = setOf("guards.json", "rule_guards.json")
        return root
            .walkTopDown()
            .filter { it.isFile && it.extension == "json" }
            .filter { file ->
                val rel = file.relativeTo(root).path.replace(File.separatorChar, '/')
                rel.substringBefore('/') !in excludedDirs && rel !in excludedFiles
            }.sortedBy { it.path }
            .toList()
    }

    private fun rulesOf(element: JsonObject): JsonArray = element.getValue("rules").jsonArray

    @Test
    fun `bundled asset is the union of the rule files`() {
        val fromFiles = linkedMapOf<String, JsonObject>()
        for (file in ruleFiles()) {
            for (rule in rulesOf(json.parseToJsonElement(file.readText()).jsonObject)) {
                val obj = rule.jsonObject
                val id = obj.getValue("id").jsonPrimitive.content
                assertThat(fromFiles).doesNotContainKey(id)
                fromFiles[id] = obj
            }
        }
        val asset =
            json
                .parseToJsonElement(
                    firstExisting("src/main/assets/default_rules.json", "app/src/main/assets/default_rules.json").readText(),
                ).jsonObject
        val fromAsset = rulesOf(asset).map { it.jsonObject }.associateBy { it.getValue("id").jsonPrimitive.content }
        assertThat(rulesOf(asset)).hasSize(fromAsset.size)
        assertThat(fromAsset.keys).containsExactlyElementsIn(fromFiles.keys)
        for ((id, definition) in fromFiles) {
            assertThat(fromAsset.getValue(id)).isEqualTo(definition)
        }
    }
}
