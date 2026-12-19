package io.ipstb.tv.ui.components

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
import io.ipstb.tv.ui.theme.Sand

enum class ButtonStyle { Normal, Primary, Ghost }

/**
 * A focusable surface the SAND way: a hairline border at rest; with focus, a
 * lighter fill, the amber ring, and a small lift.
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun SandSurface(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(8.dp),
    container: Color = Sand.Raised,
    focusedContainer: Color = Sand.RaisedFocus,
    content: Color = Sand.Text,
    focusedContent: Color = Sand.Text,
    border: Color = Sand.Border,
    focusedScale: Float = 1.06f,
    ringWidth: Dp = Sand.FocusRing,
    enabled: Boolean = true,
    onLongClick: (() -> Unit)? = null,
    body: @Composable BoxScope.() -> Unit,
) {
    Surface(
        onClick = onClick,
        onLongClick = onLongClick,
        enabled = enabled,
        modifier = modifier,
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
            focusedBorder = Border(BorderStroke(ringWidth, Sand.AccentBright), shape = shape),
            pressedBorder = Border(BorderStroke(ringWidth, Sand.AccentBright), shape = shape),
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = focusedScale),
        glow = ClickableSurfaceDefaults.glow(),
    ) {
        body()
    }
}

/** `.btn`, `.btn-primary`, `.btn-ghost`. */
@Composable
fun SandButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: ButtonStyle = ButtonStyle.Normal,
    enabled: Boolean = true,
) {
    val primary = style == ButtonStyle.Primary
    SandSurface(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        container = when (style) {
            ButtonStyle.Normal -> Sand.Raised
            ButtonStyle.Primary -> Sand.Accent
            ButtonStyle.Ghost -> Color.Transparent
        },
        focusedContainer = if (primary) Sand.AccentBright else Sand.RaisedFocus,
        content = if (primary) Sand.Ink else Sand.Text,
        focusedContent = if (primary) Sand.Ink else Sand.Text,
        border = if (primary) Sand.Accent else Sand.Border,
    ) {
        Text(
            text,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 9.dp),
            fontSize = 16.sp,
            fontWeight = if (primary) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}

/**
 * The player's button: a translucent pill that turns amber with dark text
 * when it has focus, as in SAND TV's player.
 */
@Composable
fun Pill(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(20.dp)
    SandSurface(
        onClick = onClick,
        modifier = modifier,
        shape = shape,
        container = Sand.PillIdle,
        focusedContainer = Sand.AccentBright,
        content = Sand.Text,
        focusedContent = Sand.Ink,
        border = Color.Transparent,
        ringWidth = 0.dp,
        focusedScale = 1.08f,
    ) {
        Text(text, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp), fontSize = 15.sp, fontWeight = FontWeight.Bold)
    }
}

/** `.tab`: quiet until chosen, when it gets a raised fill and an amber edge. */
@Composable
fun SandTab(text: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    SandSurface(
        onClick = onClick,
        modifier = modifier,
        container = if (selected) Sand.Raised else Color.Transparent,
        border = if (selected) Sand.Accent else Color.Transparent,
        focusedScale = 1.03f,
    ) {
        Text(
            text,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
            fontSize = 15.sp,
            maxLines = 1,
            color = if (selected) Sand.Text else Sand.Muted,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}
