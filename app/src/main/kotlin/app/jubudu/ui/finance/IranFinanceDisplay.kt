package app.jubudu.ui.finance

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.jubudu.R
import app.jubudu.data.db.TransactionEntity
import app.jubudu.data.db.TransactionFlags
import app.jubudu.domain.model.MerchantCategory
import app.jubudu.domain.model.MoneyFormat

/** Why a row carries the small "?" chip (finance-port-spec 6). */
enum class UncertainReason { MERCHANT_MATCH, GENERIC_PARSE }

/** Pure display rules of the Iranian finance rows, JVM-testable. */
object IranFinanceDisplay {
    private const val CARD_PREFIX = "card ••"

    private val KIND_FA =
        mapOf(
            "purchase" to "خرید",
            "bill" to "قبض",
            "card-transfer" to "کارت به کارت",
            "instant-transfer" to "پل",
            "account-transfer" to "انتقال سپرده",
            "paya" to "پایا",
            "satna" to "ساتنا",
            "fee" to "کارمزد",
            "cash" to "برداشت نقدی",
            "cash-deposit" to "واریز نقدی",
            "batch-deposit" to "واریز گروهی",
            "reversal" to "برگشت",
            "dividend" to "سود",
            "cheque" to "چک",
            "card" to "کارت",
            "modern-banking" to "بانکداری مدرن",
            "branch" to "شعبه",
            "receive" to "دریافت",
            "topup" to "شارژ",
            "own-transfer" to "بین حساب های خودم",
            "other" to "تراکنش",
        )

    private val KIND_EN =
        mapOf(
            "purchase" to "Purchase",
            "bill" to "Bill",
            "card-transfer" to "Card transfer",
            "instant-transfer" to "Instant transfer",
            "account-transfer" to "Account transfer",
            "paya" to "Paya transfer",
            "satna" to "Satna transfer",
            "fee" to "Fee",
            "cash" to "Cash withdrawal",
            "cash-deposit" to "Cash deposit",
            "batch-deposit" to "Batch deposit",
            "reversal" to "Reversal",
            "dividend" to "Dividend",
            "cheque" to "Cheque",
            "card" to "Card",
            "modern-banking" to "Modern banking",
            "branch" to "Branch",
            "receive" to "Received",
            "topup" to "Top-up",
            "own-transfer" to "Between my accounts",
            "other" to "Transaction",
        )

    /** The display label of an operation kind, in Persian or English; unknown kinds read as "other". */
    fun kindLabel(
        kind: String?,
        persian: Boolean,
    ): String {
        val table = if (persian) KIND_FA else KIND_EN
        return table[kind] ?: table.getValue("other")
    }

    /** True for rows derived by the Iranian finance path. */
    fun isIranian(tx: TransactionEntity): Boolean = tx.ruleId != null

    /**
     * The row title: user title or merchant, else the counterparty card, else the kind label (spec 6). Rows of the host
     * parsers keep the host rule (merchant, else bank name, else [fallback]).
     */
    fun title(
        tx: TransactionEntity,
        persian: Boolean,
        fallback: String,
    ): String {
        val merchant = tx.merchantName?.takeIf { it.isNotBlank() }
        if (!isIranian(tx)) return merchant ?: tx.bankName.ifBlank { fallback }
        if (merchant == null) return kindLabel(tx.kind, persian)
        if (merchant.startsWith(CARD_PREFIX)) {
            val tail = merchant.removePrefix(CARD_PREFIX)
            return (if (persian) "کارت ••" else "Card ••") + tail
        }
        return merchant
    }

    fun uncertainReason(tx: TransactionEntity): UncertainReason? =
        when {
            tx.flags and TransactionFlags.MERCHANT_UNCERTAIN != 0 -> UncertainReason.MERCHANT_MATCH
            tx.flags and TransactionFlags.GENERIC_PARSE != 0 -> UncertainReason.GENERIC_PARSE
            else -> null
        }

    /** The last four digits shown for an account key (`••1234`); empty when the key has no digits (the bank's main account). */
    fun accountTail(accountNumber: String): String {
        val digits = accountNumber.filter { it in '0'..'9' }
        return if (digits.length > 4) digits.takeLast(4) else digits
    }

    /** "Salary ••1234" with a nickname, "••1234" without; null when there is nothing to show. */
    fun accountLabel(
        accountNumber: String,
        nickname: String?,
    ): String? {
        val tail = accountTail(accountNumber).takeIf { it.isNotEmpty() }?.let { "••$it" }
        val name = nickname?.trim()?.takeIf { it.isNotEmpty() }
        return when {
            name != null && tail != null -> "$name $tail"
            name != null -> name
            else -> tail
        }
    }
}

/** The title of a finance row, following the user's digit/language setting for the Iranian labels. */
@Composable
fun transactionTitle(tx: TransactionEntity): String =
    IranFinanceDisplay.title(tx, MoneyFormat.iranDisplay.persianDigits, stringResource(R.string.finance_transaction))

/** A row title with the small "?" chip when the merchant match or the parse is uncertain. */
@Composable
fun TransactionTitleText(
    tx: TransactionEntity,
    style: TextStyle = MaterialTheme.typography.bodyLarge,
    modifier: Modifier = Modifier,
) {
    val reason = IranFinanceDisplay.uncertainReason(tx)
    if (reason == null) {
        Text(text = transactionTitle(tx), style = style, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = modifier)
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier) {
        Text(
            text = transactionTitle(tx),
            style = style,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        UncertainChip(reason)
    }
}

@Composable
fun UncertainChip(reason: UncertainReason) {
    val description = uncertainExplanation(reason)
    Surface(
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.padding(start = 6.dp).semantics { contentDescription = description },
    ) {
        Text(
            text = "?",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 6.dp),
        )
    }
}

@Composable
fun uncertainExplanation(reason: UncertainReason): String =
    when (reason) {
        UncertainReason.MERCHANT_MATCH -> stringResource(R.string.finance_uncertain_merchant)
        UncertainReason.GENERIC_PARSE -> stringResource(R.string.finance_uncertain_generic)
    }

/** The account part of a Finance-tab row subtitle: the tail of an Iranian key, the stored last-4 otherwise. */
fun rowAccountText(tx: TransactionEntity): String? =
    if (IranFinanceDisplay.isIranian(tx)) {
        IranFinanceDisplay.accountLabel(tx.accountNumber, null)
    } else {
        tx.accountNumber.takeIf { it.isNotBlank() }
    }

/** The display name of a spending category. */
@Composable
fun merchantCategoryLabel(category: MerchantCategory): String =
    stringResource(
        when (category) {
            MerchantCategory.FOOD -> R.string.finance_category_food
            MerchantCategory.SHOPPING -> R.string.finance_category_shopping
            MerchantCategory.TRANSPORTATION -> R.string.finance_category_transportation
            MerchantCategory.TRAVEL_HOTEL -> R.string.finance_category_travel_hotel
            MerchantCategory.ENTERTAINMENT -> R.string.finance_category_entertainment
            MerchantCategory.EDUCATION -> R.string.finance_category_education
            MerchantCategory.HOSPITAL -> R.string.finance_category_hospital
            MerchantCategory.UTILITY_BILL -> R.string.finance_category_utility_bill
            MerchantCategory.INVESTMENT -> R.string.finance_category_investment
            MerchantCategory.TRANSFER -> R.string.finance_category_transfer
            MerchantCategory.RECHARGE -> R.string.finance_category_recharge
            MerchantCategory.OTHER -> R.string.finance_category_other
        },
    )
