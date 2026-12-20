package io.cobalt.tv.ui.theme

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
 * Cobalt: the deep navy of the icon's plate for the ground, panels a step
 * lighter and bluer, cobalt blue (#0047AB) for what is chosen, and focus drawn
 * as a bright cobalt ring, from the icon's gradient, that cannot be missed
 * from the sofa.
 */
object Cobalt {
    val Bg = Color(0xFF030824)
    val Surface = Color(0xFF0A1236)
    val Raised = Color(0xFF111C4A)
    val RaisedFocus = Color(0xFF1A2A66)
    val Border = Color(0xFF1C2B63)
    val Text = Color(0xFFE8EEFF)
    val Muted = Color(0xFF9AA8D1)
    val Faint = Color(0xFF6474A3)

    /** Cobalt blue: primary buttons, chosen tabs, the playing channel. */
    val Accent = Color(0xFF0047AB)

    /** The bright end of the icon's gradient: the focus ring, progress, highlights. */
    val AccentBright = Color(0xFF3B7CFF)
    val Warn = Color(0xFFFBBF24)
    val Error = Color(0xFFF87171)

    /** Text on cobalt. */
    val Ink = Color(0xFFFFFFFF)
    val Panel = Color(0xF00A1236)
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
fun CobaltTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Cobalt.Accent,
            onPrimary = Cobalt.Ink,
            secondary = Cobalt.AccentBright,
            onSecondary = Cobalt.Ink,
            background = Cobalt.Bg,
            onBackground = Cobalt.Text,
            surface = Cobalt.Surface,
            onSurface = Cobalt.Text,
            surfaceVariant = Cobalt.Raised,
            onSurfaceVariant = Cobalt.Muted,
            error = Cobalt.Error,
            border = Cobalt.Border,
        ),
    ) {
        CompositionLocalProvider(LocalContentColor provides Cobalt.Text, content = content)
    }
}
