package io.ipstb.tv.ui.theme

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.darkColorScheme

/**
 * SAND TV's look, carried over: a navy ground, raised panels a step lighter,
 * one amber accent, and focus drawn as a bright amber ring that cannot be
 * missed from the sofa.
 */
object Sand {
    val Bg = Color(0xFF0A0E17)
    val Surface = Color(0xFF111827)
    val Raised = Color(0xFF1A2332)
    val RaisedFocus = Color(0xFF243247)
    val Border = Color(0xFF1E2D3D)
    val Text = Color(0xFFE2E8F0)
    val Muted = Color(0xFF94A3B8)
    val Faint = Color(0xFF64748B)
    val Accent = Color(0xFFD97706)
    val AccentBright = Color(0xFFF59E0B)
    val Warn = Color(0xFFFBBF24)
    val Error = Color(0xFFF87171)
    val Ink = Color(0xFF111111)
    val Panel = Color(0xF0111827)
    val PillIdle = Color(0x40FFFFFF)

    /** Overscan: TVs crop the edge of the picture, so nothing lives near it. */
    val ScreenPadding = PaddingValues(horizontal = 48.dp, vertical = 32.dp)

    val FocusRing = 3.dp

    val H1 = TextStyle(fontSize = 30.sp, fontWeight = FontWeight.SemiBold, color = Text, lineHeight = 36.sp)
    val H2 = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = Text)
    val Body = TextStyle(fontSize = 16.sp, color = Text, lineHeight = 22.sp)
    val Lede = TextStyle(fontSize = 16.sp, color = Muted, lineHeight = 23.sp)
    val Small = TextStyle(fontSize = 13.sp, color = Muted)
    val Mono = TextStyle(fontFamily = FontFamily.Monospace, color = Text)
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun IpstbTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Sand.Accent,
            onPrimary = Sand.Ink,
            secondary = Sand.AccentBright,
            onSecondary = Sand.Ink,
            background = Sand.Bg,
            onBackground = Sand.Text,
            surface = Sand.Surface,
            onSurface = Sand.Text,
            surfaceVariant = Sand.Raised,
            onSurfaceVariant = Sand.Muted,
            error = Sand.Error,
            border = Sand.Border,
        ),
    ) {
        CompositionLocalProvider(LocalContentColor provides Sand.Text, content = content)
    }
}
