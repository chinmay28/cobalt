package io.cobalt.tv.ui.theme

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.cobalt.tv.FormFactor

/**
 * How a screen should be laid out: for a remote or a finger, and whether the
 * window is too small for the TV's side-by-side columns — a phone either way
 * up. A tablet held sideways gets the TV's layout, driven by touch.
 */
@Immutable
data class Layout(val formFactor: FormFactor, val compact: Boolean) {
    val touch: Boolean get() = formFactor == FormFactor.TOUCH

    companion object {
        /** Narrower or shorter than this, a window is compact. */
        val MIN_WIDE_WIDTH: Dp = 720.dp
        val MIN_WIDE_HEIGHT: Dp = 480.dp

        val Tv = Layout(FormFactor.TV, compact = false)

        fun of(formFactor: FormFactor, width: Dp, height: Dp): Layout = Layout(
            formFactor,
            // A TV is always laid out as one, whatever density it reports.
            compact = formFactor == FormFactor.TOUCH && (width < MIN_WIDE_WIDTH || height < MIN_WIDE_HEIGHT),
        )
    }
}

val LocalLayout = staticCompositionLocalOf { Layout.Tv }

/** Margins: a TV's overscan, a phone's thumb room. */
val Cobalt.screenPadding: PaddingValues
    @Composable @ReadOnlyComposable
    get() {
        val layout = LocalLayout.current
        return when {
            layout.compact -> PaddingValues(horizontal = 14.dp, vertical = 12.dp)
            layout.touch -> PaddingValues(horizontal = 28.dp, vertical = 20.dp)
            else -> ScreenPadding
        }
    }
