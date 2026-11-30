package app.jubudu.domain.irfinance

import app.jubudu.domain.iranrules.IranCodeExtractor
import app.jubudu.domain.iranrules.IranPackAsset
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.time.OffsetDateTime

/**
 * Lab parity tool (finance-port-spec 7.2): `IrFinanceCli <pack.json> <messages.jsonl>` reads rows with `sender`, `body`
 * and `receivedAt` (epoch milliseconds or ISO with offset) and prints one JSON line per row with the extractor's result.
 * Not part of the app; used for the private comparison with the reference.
 */
object IrFinanceCli {
    @JvmStatic
    fun main(args: Array<String>) {
        require(args.size == 2) { "usage: IrFinanceCli <pack.json> <messages.jsonl>" }
        val asset = IranPackAsset.parse(File(args[0]).readText())
        val extractor = IrFinanceExtractor(IrFinancePack.from(asset), IranCodeExtractor(asset))
        File(args[1]).useLines { lines ->
            for (line in lines.filter { it.isNotBlank() }) {
                val row = Json.parseToJsonElement(line).jsonObject
                val receivedAt = receivedAtOf(row)
                val sender = row.getValue("sender").jsonPrimitive.content
                val result = extractor.extract(sender, row.getValue("body").jsonPrimitive.content, receivedAt)
                println(render(row["id"]?.jsonPrimitive?.content, result))
            }
        }
    }

    private fun receivedAtOf(row: JsonObject): Long {
        val p = row["receivedAt"]?.jsonPrimitive ?: return 0L
        return p.longOrNull ?: OffsetDateTime.parse(p.content).toInstant().toEpochMilli()
    }

    internal fun render(
        id: String?,
        r: IrFinanceResult,
    ): String =
        buildJsonObject {
            id?.let { put("id", it) }
            when (r) {
                is IrFinanceResult.Ledger -> {
                    put("result", "ledger")
                    put("ruleId", r.ruleId)
                    put("direction", r.direction.name.lowercase())
                    put("amountRial", r.amountRial)
                    r.balanceRial?.let { put("balanceRial", it) }
                    put("accountKey", r.account.key)
                    put("occurredAt", r.occurredAt)
                    put("timeSource", r.timeSource.name)
                    put("kind", r.kind)
                }

                is IrFinanceResult.BalanceOnly -> {
                    put("result", "balance")
                    put("ruleId", r.ruleId)
                    put("balanceRial", r.balanceRial)
                    put("accountKey", r.account.key)
                    put("occurredAt", r.at)
                }

                is IrFinanceResult.Authorisation -> {
                    put("result", "authorisation")
                    put("ruleId", r.ruleId)
                    put("kind", r.kind)
                    put("amountRial", r.amountRial)
                    r.merchant?.let { put("merchant", it) }
                    put("occurredAt", r.at)
                }

                is IrFinanceResult.NotFinance -> {
                    put("result", "none")
                    r.ruleId?.let { put("ruleId", it) }
                    put("reason", r.reason)
                }
            }
        }.toString()
}
