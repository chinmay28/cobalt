package io.cobalt.tv.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.remember
import io.cobalt.tv.ui.theme.LocalLayout
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import io.cobalt.tv.ui.theme.Cobalt

enum class ButtonStyle { Normal, Primary, Ghost }

/**
 * A focusable surface the SAND way: a hairline border at rest; with focus, a
 * lighter fill, the blue ring, and a small lift.
 */
@OptIn(ExperimentalTvMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun CobaltSurface(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(8.dp),
    container: Color = Cobalt.Raised,
    focusedContainer: Color = Cobalt.RaisedFocus,
    content: Color = Cobalt.Text,
    focusedContent: Color = Cobalt.Text,
    border: Color = Cobalt.Border,
    focusedScale: Float = 1.06f,
    ringWidth: Dp = Cobalt.FocusRing,
    enabled: Boolean = true,
    onLongClick: (() -> Unit)? = null,
    body: @Composable BoxScope.() -> Unit,
) {
    // The TV surface answers the remote's OK, not a finger: on a touch screen
    // a tap and a long press are taken here, and show as the press does.
    val interactions = remember { MutableInteractionSource() }
    val touch = LocalLayout.current.touch
    Surface(
        onClick = onClick,
        onLongClick = onLongClick,
        enabled = enabled,
        interactionSource = interactions,
        modifier = if (touch) {
            modifier.combinedClickable(
                interactionSource = interactions,
                indication = null,
                enabled = enabled,
                onLongClick = onLongClick,
                onClick = onClick,
            )
        } else {
            modifier
        },
        shape = ClickableSurfaceDefaults.shape(shape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = container,
            contentColor = content,
            focusedContainerColor = focusedContainer,
            focusedContentColor = focusedContent,
            pressedContainerColor = focusedContainer,
            pressedContentColor = focusedContent,
            disabledContainerColor = container.copy(alpha = 0.4f),
            disabledContentColor = content.copy(alpha = 0.4f),
        ),
        border = ClickableSurfaceDefaults.border(
            border = Border(BorderStroke(1.dp, border), shape = shape),
            focusedBorder = Border(BorderStroke(ringWidth, Cobalt.AccentBright), shape = shape),
            pressedBorder = Border(BorderStroke(ringWidth, Cobalt.AccentBright), shape = shape),
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = focusedScale),
        glow = ClickableSurfaceDefaults.glow(),
    ) {
        body()
    }
}

/** `.btn`, `.btn-primary`, `.btn-ghost`. */
@Composable
fun CobaltButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: ButtonStyle = ButtonStyle.Normal,
    enabled: Boolean = true,
    /** Less padding, for a header with several. */
    compact: Boolean = false,
) {
    val primary = style == ButtonStyle.Primary
    CobaltSurface(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        container = when (style) {
            ButtonStyle.Normal -> Cobalt.Raised
            ButtonStyle.Primary -> Cobalt.Accent
            ButtonStyle.Ghost -> Color.Transparent
        },
        focusedContainer = if (primary) Cobalt.AccentBright else Cobalt.RaisedFocus,
        content = if (primary) Cobalt.Ink else Cobalt.Text,
        focusedContent = if (primary) Cobalt.Ink else Cobalt.Text,
        border = if (primary) Cobalt.Accent else Cobalt.Border,
    ) {
        Text(
            text,
            modifier = Modifier.padding(horizontal = if (compact) 14.dp else 20.dp, vertical = 9.dp),
            fontSize = 16.sp,
            maxLines = 1,
            softWrap = false,
            fontWeight = if (primary) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}

/**
 * The player's button: a translucent pill that turns blue with white text
 * when it has focus, as in SAND TV's player.
 */
@Composable
fun Pill(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(20.dp)
    CobaltSurface(
        onClick = onClick,
        modifier = modifier,
        shape = shape,
        container = Cobalt.PillIdle,
        focusedContainer = Cobalt.AccentBright,
        content = Cobalt.Text,
        focusedContent = Cobalt.Ink,
        border = Color.Transparent,
        ringWidth = 0.dp,
        focusedScale = 1.08f,
    ) {
        Text(text, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp), fontSize = 15.sp, fontWeight = FontWeight.Bold)
    }
}

/** `.tab`: quiet until chosen, when it gets a raised fill and a blue edge. */
@Composable
fun CobaltTab(text: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    CobaltSurface(
        onClick = onClick,
        modifier = modifier,
        container = if (selected) Cobalt.Raised else Color.Transparent,
        border = if (selected) Cobalt.Accent else Color.Transparent,
        focusedScale = 1.03f,
    ) {
        Text(
            text,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
            fontSize = 15.sp,
            maxLines = 1,
            color = if (selected) Cobalt.Text else Cobalt.Muted,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}
