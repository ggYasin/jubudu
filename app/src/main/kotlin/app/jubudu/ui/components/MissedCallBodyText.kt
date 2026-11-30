package app.jubudu.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import app.jubudu.domain.missedcall.MissedCallDisplay

/**
 * A message body that is an operator missed-call notice: the call sentences normally, the advertisement beneath
 * smaller and grey, as plain text (no links, no dial codes). Other bodies go to [LinkifiedBodyText] unchanged.
 */
@Composable
fun MissedCallAwareBodyText(
    body: String,
    onLinkClick: (BodyLink) -> Unit,
    modifier: Modifier = Modifier,
    style: TextStyle,
    color: Color,
) {
    val split = remember(body) { MissedCallDisplay.split(body) }
    if (split == null) {
        LinkifiedBodyText(body = body, onLinkClick = onLinkClick, modifier = modifier, style = style, color = color)
        return
    }
    Column(modifier = modifier) {
        Text(text = split.useful, style = style, color = color)
        if (split.muted.isNotEmpty()) {
            Text(
                text = split.muted,
                style = MaterialTheme.typography.bodySmall.merge(MessageTextDirection.style),
                color = color.copy(alpha = 0.55f),
            )
        }
    }
}
