package app.jubudu.domain.iranrules

import java.io.File

/** Shared helpers of the pack tests: locating repository files and reading the committed asset. */
internal object IranPackTestSupport {
    fun repoFile(repoRelativePath: String): File =
        sequenceOf(
            File(repoRelativePath),
            File("..", repoRelativePath),
            File(repoRelativePath.removePrefix("app/")),
        ).first(File::exists)

    val asset: IranPackAsset by lazy {
        IranPackAsset.parse(repoFile("app/src/main/assets/rules/iran/pack.json").readText())
    }

    /** All phrase and brand-name texts with their regexes, `re:` lines of cleanup.txt excluded. */
    fun compilablePhrases(): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        for (f in asset.families) for (p in f.phrases) if (!p.text.startsWith("re:")) out.add(p.text to p.regex)
        for (b in asset.brands) for (n in b.names) out.add(n.text to n.regex)
        for (p in asset.relationship.notEvidence) out.add(p.text to p.regex)
        return out
    }

    /** Every regex source of the pack: phrases, brand names, relationship phrases and raw cleanup patterns. */
    fun allRegexes(): List<String> =
        asset.families.flatMap { f -> f.phrases.map { it.regex } } +
            asset.brands.flatMap { b -> b.names.map { it.regex } } +
            asset.relationship.notEvidence.map { it.regex } +
            asset.finance.banks.flatMap { b -> b.templates.map { it.regex } } +
            asset.finance.merchants.map { it.regex }

    /** The text that [phrase] must match: space as one space, `~` as nothing, `{n}` as 123, `{gap}` as filler. */
    fun instantiate(
        phrase: String,
        optionalSpace: String = "",
        space: String = " ",
        gap: String = "xxxxxxxxxx",
    ): String {
        var p = phrase.removePrefix("*").removeSuffix("*")
        p = p.removePrefix("^").removeSuffix("$")
        return p
            .replace("{n}", "123")
            .replace("{gap}", gap)
            .replace("~", optionalSpace)
            .replace(Regex(" +"), space)
    }
}
