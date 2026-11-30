package app.jubudu.ui.finance

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountBalance
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.jubudu.ui.components.AvatarDefaults
import app.jubudu.ui.components.SenderAvatar

/** A rounded square in [color] with white [label] (or a built-in icon when [label] is null). Our own drawing, no official logo. */
@Composable
fun BankIconTile(
    color: Color,
    modifier: Modifier = Modifier,
    label: String? = null,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    size: Dp = AvatarDefaults.size,
) {
    Box(
        modifier = modifier.size(size).clip(RoundedCornerShape(size / 4)).background(color),
        contentAlignment = Alignment.Center,
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(size * 0.55f))
        } else if (label != null) {
            Text(
                text = label,
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = (size.value * if (label.length <= 3) 0.3f else 0.2f).sp,
                maxLines = 1,
                overflow = TextOverflow.Clip,
                modifier = Modifier.padding(horizontal = 2.dp),
            )
        }
    }
}

/** The tile of a bank key, optionally recoloured. */
@Composable
fun BankKeyTile(
    bank: IranBankIcon,
    modifier: Modifier = Modifier,
    colorOverride: Color? = null,
    size: Dp = AvatarDefaults.size,
) = BankIconTile(colorOverride ?: Color(bank.argb), modifier, label = bank.label, size = size)

/**
 * The avatar of an account: the user's icon and colour (from the stored nickname) win, then the bank's own tile, then
 * the ordinary sender avatar.
 */
@Composable
fun AccountAvatar(
    bankName: String,
    storedNickname: String?,
    richAvatars: Boolean,
    glyph: app.jubudu.ui.components.BrandGlyph,
    modifier: Modifier = Modifier,
) {
    val look = AccountLooks.look(storedNickname)
    val bank = IranBankIcons.byKey(IranBankIcons.keyFor(bankName))
    val tint = look.colorIndex?.let { Color(AccountLooks.palette[it]) }
    val vector = AccountLooks.vectorFor(look.icon)
    when {
        vector != null -> {
            BankIconTile(tint ?: bank?.let { Color(it.argb) } ?: MaterialTheme.colorScheme.primary, modifier, icon = vector)
        }

        bank != null -> {
            BankKeyTile(bank, modifier, tint)
        }

        tint != null -> {
            BankIconTile(tint, modifier, icon = Icons.Outlined.AccountBalance)
        }

        else -> {
            SenderAvatar(
                name = bankName,
                modifier = modifier,
                richAvatars = richAvatars,
                isKnownSender = bankName.isNotBlank(),
                glyph = glyph,
            )
        }
    }
}
