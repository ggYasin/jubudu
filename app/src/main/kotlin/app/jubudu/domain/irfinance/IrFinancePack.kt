package app.jubudu.domain.irfinance

import app.jubudu.domain.iranrules.IranBrand
import app.jubudu.domain.iranrules.IranPackAsset
import java.util.regex.Pattern

/** One template of a bank with its compiled pattern. */
class IrCompiledTemplate(
    val data: IrTemplateData,
) {
    val pattern: Pattern = Pattern.compile(data.regex)
}

/** One bank of the finance asset, templates compiled. */
class IrCompiledBank(
    val data: IrBankData,
) {
    val key: String get() = data.key
    val templates: List<IrCompiledTemplate> = data.templates.map { IrCompiledTemplate(it) }
    val unit: IrUnit = if (data.unit == "toman") IrUnit.TOMAN else IrUnit.RIAL

    /** The kind of an operation text by the `ops` list: first match wins, `*` at an end is a prefix, suffix or contains match. */
    fun kindOfOp(op: String): String? {
        val text = op.trim()
        for (entry in data.ops) {
            val pattern = entry.getOrNull(0) ?: continue
            val kind = entry.getOrNull(1) ?: continue
            val core = pattern.trim('*')
            val hit =
                when {
                    pattern == "*" -> true
                    pattern.startsWith("*") && pattern.endsWith("*") -> text.contains(core)
                    pattern.startsWith("*") -> text.endsWith(core)
                    pattern.endsWith("*") -> text.startsWith(core)
                    else -> text == pattern
                }
            if (hit) return kind
        }
        return null
    }
}

/** A bank known only by its brand (generic path, no data file). */
class IrGenericBank(
    val key: String,
    val ids: Set<String>,
    val names: Set<String>,
)

/**
 * The finance part of the Iranian pack asset, ready to use: compiled templates, sender-id and header lookup, cue words.
 * The Kotlin side compiles only the regex strings the build script emitted (finance-port-spec 5.4).
 */
class IrFinancePack(
    finance: IrFinanceAsset,
    brands: List<IranBrand> = emptyList(),
) {
    val banks: List<IrCompiledBank> = finance.banks.map { IrCompiledBank(it) }
    val generic: IrGenericData = finance.generic

    private val byId: Map<String, IrCompiledBank> =
        banks.flatMap { b -> b.data.ids.map { it.trim().lowercase() to b } }.toMap()

    private val genericBanks: List<IrGenericBank> =
        brands.filter { it.type == "bank" }.map { brand ->
            IrGenericBank(
                brand.key,
                brand.ids.map { it.trim().lowercase() }.toSet(),
                brand.names.map { it.text.trim() }.toSet(),
            )
        }

    private val merchantPatterns: List<Pair<Pattern, String>> =
        finance.merchants.mapNotNull { m ->
            runCatching { Pattern.compile(m.regex) to m.category }.getOrNull()
        }

    /** The display name of a bank key: the data file `name`, else the brand's first name, else the key. */
    fun displayName(key: String): String =
        bankByKey(key)?.data?.name?.takeIf { it.isNotBlank() }
            ?: genericBanks.firstOrNull { it.key == key }?.names?.firstOrNull()
            ?: key

    /** The `MerchantCategory` name of the first merchant phrase that matches [merchant] (spec 5.5), or null. */
    fun merchantCategory(merchant: String): String? = merchantPatterns.firstOrNull { it.first.matcher(merchant).find() }?.second

    fun bankByKey(key: String): IrCompiledBank? = banks.firstOrNull { it.key == key }

    /** The data-file bank whose `ids` contain the trimmed, lower-cased sender. */
    fun bankBySender(senderKey: String): IrCompiledBank? = byId[senderKey]

    /** The data-file bank whose header equals [line]. */
    fun bankByHeader(line: String): IrCompiledBank? = banks.firstOrNull { it.data.header.isNotEmpty() && it.data.header == line }

    /** A brand bank (no data file) named by the sender id. */
    fun genericBySender(senderKey: String): IrGenericBank? = genericBanks.firstOrNull { senderKey in it.ids }

    /** A brand bank whose key is spelled inside the alphanumeric sender id (`Tejarat-Bank`, `bank.melli`), or null. */
    fun genericBySenderName(senderKey: String): IrGenericBank? {
        val squeezed = senderKey.filter { it in 'a'..'z' || it in '0'..'9' }
        return genericBanks.firstOrNull { it.key.length >= MIN_KEY && it.key in squeezed }
    }

    /** A brand bank whose name is the first line (asterisks around the name are ignored). */
    fun genericByHeader(line: String): IrGenericBank? {
        val name = line.trim().trim('*').trim()
        return genericBanks.firstOrNull { name in it.names }
    }

    companion object {
        private const val MIN_KEY = 4

        fun from(asset: IranPackAsset): IrFinancePack = IrFinancePack(asset.finance, asset.brands)
    }
}
