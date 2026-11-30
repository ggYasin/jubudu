package app.jubudu.domain.iranrules

import app.jubudu.data.repository.SenderNormalizer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The invented spam fixtures (`testdata/persian/spam/decisions.jsonl`) and the code that runs them. This file is compiled into BOTH
 * the JVM unit tests and the instrumented tests (the `sharedTest` source folder), so one file of messages gives the same verdicts
 * on the JVM and on a device.
 */
object IranDecisionFixtures {
    const val FILE = "decisions.jsonl"

    @Serializable
    class UserRule(
        val id: String,
        val outcome: String,
    )

    @Serializable
    class Fixture(
        val id: String,
        val sender: String,
        val contact: Boolean = false,
        val body: String,
        @SerialName("rel") val relationship: Boolean = false,
        /** `none`, `code` or `handover`. */
        val code: String = "none",
        /** `NONE`, `NEVER` or `ALWAYS`. */
        @SerialName("override") val spamOverride: String = "NONE",
        val level: String = "NORMAL",
        val settings: Map<String, String> = emptyMap(),
        val userRule: UserRule? = null,
        val expect: String,
        val expectId: String? = null,
        /** The step of rules-port-spec 2.5.3 the message exercises: `0b`, `1` ... `7`. */
        val step: String,
        val covers: List<String> = emptyList(),
        val note: String = "",
    )

    private val json = Json { ignoreUnknownKeys = true }

    fun parse(jsonl: String): List<Fixture> =
        jsonl
            .lineSequence()
            .filter { it.isNotBlank() }
            .map { json.decodeFromString(Fixture.serializer(), it) }
            .toList()

    fun senderKey(sender: String): String = SenderNormalizer.normalize(sender, null)

    fun pack(asset: String): IranPack =
        IranPackMerge.merge(IranPackMerge.base(IranPackAsset.parse(asset)) { SenderNormalizer.normalize(it, null) }, IranOverlay.EMPTY)

    fun codeSignal(code: String): IranCodeSignal =
        when (code) {
            "code" -> IranCodeSignal.CODE
            "handover" -> IranCodeSignal.HANDOVER
            else -> IranCodeSignal.NONE
        }

    class Run(
        val analysis: IranAnalysis,
        val decision: IranDecision,
    )

    /** One full pass: analyse, then decide with the fixture's inputs. [relationship] and [switches] may be replaced for property tests. */
    fun run(
        analyser: IranAnalyser,
        pack: IranPack,
        f: Fixture,
        body: String = f.body,
        relationship: Boolean = f.relationship,
        spamOverride: String = f.spamOverride,
        userRule: UserRule? = f.userRule,
        level: String = f.level,
        settings: Map<String, String> = f.settings,
    ): Run {
        val analysis = analyser.analyse(body, f.sender, senderKey(f.sender), f.contact, codeSignal(f.code))
        val decision =
            IranDecider.decide(
                analysis = analysis,
                pack = pack,
                settings = IranSettings.of(pack, settings),
                relationship = if (relationship) RelationshipEvidence.PRESENT else RelationshipEvidence.NONE,
                switches = ConversationSwitches(SpamOverride.valueOf(spamOverride), IranLevel.valueOf(level)),
                userRule = userRule?.let { UserRuleVerdict(it.id, PackOutcome.valueOf(it.outcome)) },
            )
        return Run(analysis, decision)
    }

    /** The messages of [fixtures] whose verdict differs from the expected one, as one readable line each. */
    fun mismatches(
        pack: IranPack,
        fixtures: List<Fixture>,
    ): List<String> {
        val analyser = IranAnalyser(pack)
        val out = ArrayList<String>()
        for (f in fixtures) {
            val d = run(analyser, pack, f).decision
            val stepOk = d.step.spec == f.step
            if (d.outcome.name != f.expect || d.matchedRuleId != f.expectId || !stepOk) {
                out.add(
                    "${f.id}: expected ${f.expect} ${f.expectId} step ${f.step}, got ${d.outcome} ${d.matchedRuleId} step ${d.step.spec} (${f.note})",
                )
            }
        }
        return out
    }
}
