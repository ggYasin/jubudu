package app.jubudu.ui.finance

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountBalance
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.Apartment
import androidx.compose.material.icons.outlined.CreditCard
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Payments
import androidx.compose.material.icons.outlined.Savings
import androidx.compose.material.icons.outlined.School
import androidx.compose.material.icons.outlined.ShoppingCart
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.Work
import androidx.compose.ui.graphics.vector.ImageVector

/** The user's icon and colour choice for an account; [icon] null or [BANK_ICON] = the bank's own tile. */
data class AccountLook(
    val icon: String? = null,
    /** Index into [AccountLooks.palette]; null = the icon's default colour. */
    val colorIndex: Int? = null,
) {
    val isDefault: Boolean get() = icon == null && colorIndex == null
}

/**
 * The nickname column carries the account's name AND its look ("Salary" + icon + colour) so the existing storage and
 * backup path keep working with no schema change: `name`, then `\u2063`, then `i=<icon>;c=<index>`. A plain name
 * (every older value) decodes to the name and the default look.
 */
object AccountLooks {
    private const val SEP = '\u2063'

    const val BANK_ICON = "bank"

    val palette: List<Long> =
        listOf(
            0xFFC62828,
            0xFFEF6C00,
            0xFFF9A825,
            0xFF2E7D32,
            0xFF00897B,
            0xFF0277BD,
            0xFF283593,
            0xFF6A1B9A,
            0xFFAD1457,
            0xFF455A64,
        )

    /** The built-in finance icons (besides the bank's own), id to vector. */
    val icons: List<Pair<String, ImageVector>> =
        listOf(
            "card" to Icons.Outlined.CreditCard,
            "wallet" to Icons.Outlined.AccountBalanceWallet,
            "piggy" to Icons.Outlined.Savings,
            "building" to Icons.Outlined.Apartment,
            "cash" to Icons.Outlined.Payments,
            "home" to Icons.Outlined.Home,
            "car" to Icons.Outlined.DirectionsCar,
            "shop" to Icons.Outlined.ShoppingCart,
            "work" to Icons.Outlined.Work,
            "school" to Icons.Outlined.School,
            "star" to Icons.Outlined.Star,
            "bankbuilding" to Icons.Outlined.AccountBalance,
        )

    fun vectorFor(icon: String?): ImageVector? = icons.firstOrNull { it.first == icon }?.second

    fun name(stored: String?): String? = stored?.substringBefore(SEP)?.trim()?.ifEmpty { null }

    fun look(stored: String?): AccountLook {
        val tail = stored?.substringAfter(SEP, "") ?: return AccountLook()
        val parts = tail.split(';').mapNotNull { p -> p.split('=', limit = 2).takeIf { it.size == 2 } }.associate { it[0] to it[1] }
        val icon = parts["i"]?.takeIf { it == BANK_ICON || icons.any { (id, _) -> id == it } }
        val color = parts["c"]?.toIntOrNull()?.takeIf { it in palette.indices }
        return AccountLook(icon, color)
    }

    fun encode(
        name: String?,
        look: AccountLook,
    ): String? {
        val n = name?.replace(SEP, ' ')?.trim().orEmpty()
        if (look.isDefault) return n.ifEmpty { null }
        val tail = listOfNotNull(look.icon?.let { "i=$it" }, look.colorIndex?.let { "c=$it" }).joinToString(";")
        return "$n$SEP$tail"
    }
}
