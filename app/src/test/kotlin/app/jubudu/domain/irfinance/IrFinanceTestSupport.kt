package app.jubudu.domain.irfinance

import app.jubudu.domain.calendar.Jalali
import app.jubudu.domain.calendar.JalaliDate
import app.jubudu.domain.iranrules.IranCodeExtractor
import app.jubudu.domain.iranrules.IranPackTestSupport
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.LocalDateTime
import java.time.OffsetDateTime

/** One row of the finance fixture files under `testdata/persian/finance`. */
internal class IrFinanceFixture(
    val id: String,
    val sender: String,
    val body: String,
    val receivedAt: Long,
    val expectRuleId: String?,
)

internal object IrFinanceTestSupport {
    val pack: IrFinancePack by lazy { IrFinancePack.from(IranPackTestSupport.asset) }
    val extractor: IrFinanceExtractor by lazy { IrFinanceExtractor(pack, IranCodeExtractor(IranPackTestSupport.asset)) }
    val plainExtractor: IrFinanceExtractor by lazy { IrFinanceExtractor(pack) }

    /** The instant of Tehran wall-clock Shamsi date and time. */
    fun at(
        jy: Int,
        jm: Int,
        jd: Int,
        h: Int,
        m: Int,
        s: Int = 0,
    ): Long {
        val local = LocalDateTime.of(Jalali.toGregorian(JalaliDate(jy, jm, jd)), java.time.LocalTime.of(h, m, s))
        return local.atZone(IrDate.ZONE).toInstant().toEpochMilli()
    }

    /** Default receive time of fixtures without one: 1400/03/01 noon. */
    val defaultReceivedAt: Long by lazy { at(1400, 3, 1, 12, 0) }

    fun fixtures(): List<IrFinanceFixture> = listOf("shahr", "pasargad").flatMap { fixtures(it) }

    fun fixtures(bank: String): List<IrFinanceFixture> =
        IranPackTestSupport
            .repoFile("testdata/persian/finance/$bank.jsonl")
            .readLines()
            .filter { it.isNotBlank() }
            .map { parse(Json.parseToJsonElement(it).jsonObject) }

    fun parse(o: JsonObject): IrFinanceFixture =
        IrFinanceFixture(
            id = o.getValue("id").jsonPrimitive.content,
            sender = o.getValue("sender").jsonPrimitive.content,
            body = o.getValue("body").jsonPrimitive.content,
            receivedAt = o.text("receivedAt")?.let { OffsetDateTime.parse(it).toInstant().toEpochMilli() } ?: defaultReceivedAt,
            expectRuleId = (o["expect"] as? JsonObject)?.text("ruleId"),
        )

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    fun ruleIdOf(r: IrFinanceResult): String? =
        when (r) {
            is IrFinanceResult.Ledger -> r.ruleId
            is IrFinanceResult.BalanceOnly -> r.ruleId
            is IrFinanceResult.Authorisation -> r.ruleId
            is IrFinanceResult.NotFinance -> r.ruleId
        }
}
