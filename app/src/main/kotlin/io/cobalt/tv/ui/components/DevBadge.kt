package io.cobalt.tv.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.keyframes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import io.cobalt.tv.R
import io.cobalt.tv.ui.theme.Cobalt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Who made the app, as every one of CM Hegday's apps says it. */
object Maker {
    const val NAME = "CM Hegday"
    const val MARK = "0x434d"
    const val HOME = "github.com/chinmay28"
    const val LINE = "$NAME · $MARK · $HOME"
}

/**
 * The developer badge flash: shown over everything for [DevFlashState.SHOW_MILLIS],
 * then put away; any key puts it away sooner. Focus goes back to the mark
 * that showed it.
 */
@Stable
class DevFlashState {
    var visible by mutableStateOf(false)
        private set

    /** Bumped on every [show], so a second press replays the flash. */
    var shown by mutableStateOf(0)
        private set

    private var returnTo: FocusRequester? = null

    fun show(returnTo: FocusRequester? = null) {
        this.returnTo = returnTo
        visible = true
        shown++
    }

    fun dismiss() {
        if (!visible) return
        visible = false
        returnTo?.let { runCatching { it.requestFocus() } }
        returnTo = null
    }

    companion object {
        const val SHOW_MILLIS = 3_000L
    }
}

/** The flash every [DevMark] shows; provided once, at the root. */
val LocalDevFlash = staticCompositionLocalOf { DevFlashState() }

/**
 * `.devmark`: the developer badge, small and round, beside the version. OK
 * shows the full badge over the screen.
 */
@Composable
fun DevMark(modifier: Modifier = Modifier, size: Dp = 36.dp) {
    val flash = LocalDevFlash.current
    val me = remember { FocusRequester() }
    CobaltSurface(
        onClick = { flash.show(me) },
        modifier = modifier.focusRequester(me),
        shape = CircleShape,
        container = Color(0xFF101010),
        focusedContainer = Color(0xFF101010),
        focusedScale = 1.12f,
    ) {
        Image(
            painterResource(R.drawable.dev_badge),
            contentDescription = "Built by ${Maker.NAME} — ${Maker.MARK}",
            modifier = Modifier.size(size).clip(CircleShape),
        )
    }
}

/** `.about-badge`: the full badge, large, for the About section. OK shows it bigger still. */
@Composable
fun AboutBadge(modifier: Modifier = Modifier, size: Dp = 104.dp) {
    val flash = LocalDevFlash.current
    val me = remember { FocusRequester() }
    CobaltSurface(
        onClick = { flash.show(me) },
        modifier = modifier.focusRequester(me),
        shape = CircleShape,
        container = Color(0xFF101010),
        focusedContainer = Color(0xFF101010),
    ) {
        Image(
            painterResource(R.drawable.dev_badge_full),
            contentDescription = "Built by ${Maker.NAME} — ${Maker.MARK}",
            modifier = Modifier.size(size).clip(CircleShape),
        )
    }
}

/** `.devflash`: the full badge over a veil, the maker's home under it. */
@Composable
fun DevFlash(state: DevFlashState) {
    if (!state.visible) return
    val catcher = remember { FocusRequester() }
    val veil = remember { Animatable(0f) }
    val grow = remember { Animatable(0.82f) }

    LaunchedEffect(state.shown) {
        runCatching { catcher.requestFocus() }
        veil.snapTo(0f)
        grow.snapTo(0.82f)
        val total = DevFlashState.SHOW_MILLIS.toInt()
        kotlinx.coroutines.coroutineScope {
            launch {
                veil.animateTo(0f, keyframes {
                    durationMillis = total
                    1f at total * 7 / 100
                    1f at total * 82 / 100
                })
            }
            launch {
                grow.animateTo(1.06f, keyframes {
                    durationMillis = total
                    1.02f at total * 14 / 100
                    1f at total * 22 / 100
                    1f at total * 82 / 100
                })
            }
        }
        delay(50)
        state.dismiss()
    }

    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = veil.value }
            .background(Color(0xD1030824))
            .focusRequester(catcher)
            // Nobody waits out the badge: any key puts it away. The press is
            // eaten whole, so it does nothing underneath as well.
            .onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyUp) state.dismiss()
                true
            }
            .focusable()
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { state.dismiss() },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.fillMaxHeight(0.78f).scale(grow.value),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterVertically),
        ) {
            Image(
                painterResource(R.drawable.dev_badge_full),
                contentDescription = "Built by ${Maker.NAME} — ${Maker.MARK}",
                modifier = Modifier
                    .weight(1f, fill = false)
                    .aspectRatio(1f)
                    .clip(CircleShape)
                    .border(1.dp, Cobalt.Border, CircleShape),
            )
            Text(Maker.HOME, fontFamily = FontFamily.Monospace, fontSize = 16.sp, letterSpacing = 1.3.sp, color = Cobalt.Faint)
        }
    }
}
