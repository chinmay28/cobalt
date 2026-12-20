package io.cobalt.tv.ui.components

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import io.cobalt.tv.R
import io.cobalt.tv.ui.theme.Cobalt
import io.cobalt.tv.ui.theme.LocalLayout
import io.cobalt.tv.ui.theme.screenPadding
import kotlinx.coroutines.delay

/** The icon and the name. */
@Composable
fun Brand(modifier: Modifier = Modifier, size: Dp = 28.dp, fontSize: Int = 19) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Image(painterResource(R.drawable.logo), contentDescription = null, modifier = Modifier.size(size))
        Text("Cobalt TV", fontSize = fontSize.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.4.sp)
    }
}

@Composable
fun Logo(size: Dp = 80.dp) {
    Image(painterResource(R.drawable.logo), contentDescription = null, modifier = Modifier.size(size))
}

/** The time now, ticking every [everyMillis]. */
@Composable
fun rememberNow(everyMillis: Long = 15_000): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(everyMillis) {
        while (true) {
            delay(everyMillis - System.currentTimeMillis() % everyMillis)
            now = System.currentTimeMillis()
        }
    }
    return now
}

/** `.code-box`: one framed cell of a code, blue when filled, grey when next. */
@Composable
fun CodeBox(text: String, state: CodeBoxState, width: Dp = 58.dp, height: Dp = 66.dp, fontSize: Int = 30) {
    val border = when (state) {
        CodeBoxState.Filled -> Cobalt.Accent
        CodeBoxState.Next -> Cobalt.Muted
        CodeBoxState.Empty -> Cobalt.Border
    }
    Box(
        Modifier
            .size(width, height)
            .clip(RoundedCornerShape(10.dp))
            .background(Cobalt.Surface)
            .border(2.dp, border, RoundedCornerShape(10.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, fontSize = fontSize.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
    }
}

enum class CodeBoxState { Empty, Next, Filled }

/** A MAC address in six code boxes, as the portal will receive it. */
@Composable
fun MacBoxes(boxes: List<String>, modifier: Modifier = Modifier, small: Boolean = false) {
    val next = boxes.indexOfFirst { it.length < 2 }
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(if (small) 6.dp else 10.dp), verticalAlignment = Alignment.CenterVertically) {
        boxes.forEachIndexed { i, text ->
            if (i > 0) Text(":", fontSize = if (small) 18.sp else 26.sp, color = Cobalt.Muted)
            CodeBox(
                text = text,
                state = when {
                    text.length == 2 -> CodeBoxState.Filled
                    i == next -> CodeBoxState.Next
                    else -> CodeBoxState.Empty
                },
                width = if (small) 42.dp else 64.dp,
                height = if (small) 46.dp else 70.dp,
                fontSize = if (small) 20 else 30,
            )
        }
    }
}

/** A thin bar of how far through something is: the guide's progress, SAND's seek bar at rest. */
@Composable
fun ProgressLine(fraction: Float, modifier: Modifier = Modifier, height: Dp = 4.dp) {
    Box(
        modifier
            .height(height)
            .clip(RoundedCornerShape(height))
            .background(Color(0x55FFFFFF)),
    ) {
        Box(
            Modifier
                .fillMaxHeight()
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .clip(RoundedCornerShape(height))
                .background(Cobalt.AccentBright),
        )
    }
}

/** `.toast`: a raised note at the bottom, for a moment. */
@Composable
fun Toast(text: String?, modifier: Modifier = Modifier) {
    if (text == null) return
    // Above a phone's navigation bar and what is playing; above a TV's line of hints.
    val lift = if (LocalLayout.current.compact) 136.dp else 58.dp
    Box(modifier.fillMaxSize().padding(start = 16.dp, end = 16.dp, bottom = lift), contentAlignment = Alignment.BottomCenter) {
        Text(
            text,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(Cobalt.Raised)
                .border(1.dp, Cobalt.Border, RoundedCornerShape(10.dp))
                .padding(horizontal = 22.dp, vertical = 11.dp),
        )
    }
}

/** The number being typed on the remote, top right, in code boxes. */
@Composable
fun NumberEntry(digits: String, modifier: Modifier = Modifier) {
    if (digits.isEmpty()) return
    Box(modifier.fillMaxSize().padding(Cobalt.screenPadding), contentAlignment = Alignment.TopEnd) {
        Row(
            Modifier
                .clip(RoundedCornerShape(14.dp))
                .background(Cobalt.Panel)
                .padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            digits.forEach { CodeBox(it.toString(), CodeBoxState.Filled, width = 46.dp, height = 56.dp, fontSize = 28) }
            CodeBox("", CodeBoxState.Next, width = 46.dp, height = 56.dp, fontSize = 28)
        }
    }
}

/** A centred screen: logo or brand on top, headline, lede, and whatever follows. */
@Composable
fun CenterScreen(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(
        modifier
            .fillMaxSize()
            .background(Cobalt.Bg)
            .padding(Cobalt.screenPadding),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) { content() }
}

@Composable
fun Lede(text: String, modifier: Modifier = Modifier) {
    Text(text, style = Cobalt.Lede, textAlign = TextAlign.Center, modifier = modifier.widthIn(max = 560.dp).padding(bottom = 18.dp))
}

/** The remote's keys for a screen, along the bottom; nothing on a touch screen, which has no remote. */
@Composable
fun RemoteHint(text: String, modifier: Modifier = Modifier) {
    if (LocalLayout.current.touch) return
    Text(text, style = Cobalt.Small.copy(color = Cobalt.Faint), modifier = modifier.padding(top = 10.dp), maxLines = 1)
}

/**
 * Two columns side by side, each scrolling on its own; on a compact screen,
 * one after the other in a single scrolling column.
 */
@Composable
fun AdaptiveColumns(
    modifier: Modifier = Modifier,
    gap: Dp = 56.dp,
    first: @Composable ColumnScope.() -> Unit,
    second: @Composable ColumnScope.() -> Unit,
) {
    if (LocalLayout.current.compact) {
        Column(modifier.verticalScroll(rememberScrollState())) {
            first()
            second()
            Spacer(Modifier.height(24.dp))
        }
    } else {
        Row(modifier, horizontalArrangement = Arrangement.spacedBy(gap)) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), content = first)
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), content = second)
        }
    }
}
