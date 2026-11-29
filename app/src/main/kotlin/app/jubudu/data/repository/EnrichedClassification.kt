package app.jubudu.data.repository

import app.jubudu.data.db.MessageEntity
import app.jubudu.domain.model.Category
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * The ONE place that copies an enrichment result into a [MessageEntity]:
 * `category`, `subCategory`, `extractedOtp` and `extractedDataJson`. Every
 * persist path (live ingest, MMS completion, imports, re-sort) goes through
 * here, so a field can never be set at one site and forgotten at another.
 *
 * A null [enriched] (only the imported-MMS path can have none) yields
 * [Category.PERSONAL] with no sub-category, OTP or extracted data.
 *
 * Sites that build a fresh entity pass a placeholder `category` to the
 * constructor (it has no default) and chain this call, which overwrites it.
 */
internal fun MessageEntity.withClassification(
    enriched: MessageRepositoryImpl.Enriched?,
    json: Json,
): MessageEntity =
    copy(
        category = enriched?.result?.category ?: Category.PERSONAL,
        subCategory = enriched?.result?.subCategory,
        extractedOtp = enriched?.otpCode,
        matchedRuleId = enriched?.result?.matchedRuleId,
        extractedDataJson = enriched?.let { encodeExtractedData(json, it.extracted) },
    )

private fun encodeExtractedData(
    json: Json,
    extracted: Map<String, String>,
): String? =
    if (extracted.isEmpty()) {
        null
    } else {
        json.encodeToString(MapSerializer(String.serializer(), String.serializer()), extracted)
    }
