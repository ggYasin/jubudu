package app.jubudu.domain.irfinance

import kotlinx.serialization.Serializable

/**
 * The `finance` key of the Iranian pack asset, as emitted by `scripts/build_iran_rules.py` (finance-port-spec 5.4).
 * Templates are compiled to regex strings by the script ONLY; the app compiles the emitted strings and nothing else.
 */
@Serializable
data class IrFinanceAsset(
    val banks: List<IrBankData> = emptyList(),
    val generic: IrGenericData = IrGenericData(),
    val merchants: List<IrMerchantPhrase> = emptyList(),
)

@Serializable
data class IrBankData(
    val key: String,
    val name: String,
    /** `rial` or `toman`: the unit of an amount without a unit word. */
    val unit: String = "rial",
    val feecap: Long = 0,
    /** Sender ids, lower case, exactly as the trimmed lower-cased sender. */
    val ids: List<String> = emptyList(),
    val header: String = "",
    /** `[operation text, kind]` in file order; a `*` at either end of the text is a prefix, suffix or contains match. */
    val ops: List<List<String>> = emptyList(),
    /** `purchase` / `transfer`: the debit kinds a code of that type may join. */
    val join: Map<String, List<String>> = emptyMap(),
    val templates: List<IrTemplateData> = emptyList(),
)

@Serializable
data class IrTemplateData(
    val id: String,
    @kotlinx.serialization.SerialName("class") val templateClass: String,
    val dir: String = "",
    val kind: String = "",
    /** `sender` or empty. */
    val requires: String = "",
    /** Anchored regex over the whole finance text. */
    val regex: String,
    /** Names of the capture groups, in group order (`amount`, `date:md`, a choice name, ...). */
    val groups: List<String> = emptyList(),
    /** Choice name to `[literal text, key]` pairs; the matched text of the group is looked up in the list. */
    val choices: Map<String, List<List<String>>> = emptyMap(),
)

@Serializable
data class IrGenericData(
    val guard: List<String> = emptyList(),
    val debit: List<String> = emptyList(),
    val credit: List<String> = emptyList(),
    val balance: List<String> = emptyList(),
    val balanceNot: List<String> = emptyList(),
    val account: List<String> = emptyList(),
)

@Serializable
data class IrMerchantPhrase(
    val text: String,
    val regex: String,
    /** A `MerchantCategory` name. */
    val category: String,
)
