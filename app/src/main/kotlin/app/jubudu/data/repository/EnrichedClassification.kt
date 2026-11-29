package app.jubudu.data.repository

import app.jubudu.data.db.MessageEntity
import app.jubudu.domain.model.Category
import app.jubudu.domain.model.SubCategory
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
): MessageEntity {
    val classified = enriched?.result?.category ?: Category.PERSONAL
    // The user's own choice is the FINAL OVERRIDE: the classifier still ran (matchedRuleId
    // records what the rules would do), but the stored category is the choice.
    val choice = userCategory
    if (choice == Category.SPAM) {
        // A hand-marked spam message keeps no code, no sub-category and no extracts, so nothing
        // can rescue it out of Spam and no finance row can derive from it.
        return copy(
            category = Category.SPAM,
            subCategory = null,
            extractedOtp = null,
            matchedRuleId = enriched?.result?.matchedRuleId,
            extractedDataJson = null,
        )
    }
    val sub = enriched?.result?.subCategory
    return copy(
        category = choice ?: classified,
        // "Not spam" over a scam verdict: the scam flag no longer applies.
        subCategory = if (choice != null && sub == SubCategory.SCAM) null else sub,
        extractedOtp = enriched?.otpCode,
        matchedRuleId = enriched?.result?.matchedRuleId,
        extractedDataJson = enriched?.let { encodeExtractedData(json, it.extracted) },
    )
}

private fun encodeExtractedData(
    json: Json,
    extracted: Map<String, String>,
): String? =
    if (extracted.isEmpty()) {
        null
    } else {
        json.encodeToString(MapSerializer(String.serializer(), String.serializer()), extracted)
    }
