package io.cobalt.tv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import io.cobalt.player.PlaybackState
import io.cobalt.player.item
import io.cobalt.stalker.Catchup
import io.cobalt.stalker.Channel
import io.cobalt.stalker.Playable
import io.cobalt.tv.TimeText
import io.cobalt.tv.AppViewModel
import io.cobalt.tv.Messages
import io.cobalt.tv.RemoteAction
import io.cobalt.tv.Screen
import io.cobalt.tv.formatPosition
import io.cobalt.tv.browse.Neighbours
import io.cobalt.tv.ui.components.Glyph
import io.cobalt.tv.ui.components.Pill
import io.cobalt.tv.ui.components.ProgressLine
import io.cobalt.tv.ui.components.VideoSurface
import io.cobalt.tv.ui.theme.Cobalt
import io.cobalt.tv.ui.components.CastingNotice
import io.cobalt.tv.ui.theme.LocalLayout
import io.cobalt.tv.ui.theme.screenPadding
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.delay

/**
 * A film, episode, station or track, full screen. On the Fire TV remote:
 * Select or Play/Pause pauses and plays on; ◀ ▶ and Rewind / Fast-forward
 * skip back 10 s and on 30 s; ▲ shows the bar; ▼ goes down to the bar's
 * buttons where an episode has one before or after it, and ▲ or Back comes
 * back up; Channel ▲▼ step to the next and previous episode; Back leaves,
 * remembering where it was. The bar hides itself after a few seconds of
 * playing.
 *
 * Under a finger a tap shows the controls instead: back 10 s, pause and on
 * 30 s in the middle of the picture, the way back at its top, and the
 * episodes either side under the bar to drag along.
 */
private val time = TimeText()

@Composable
fun MediaPlayerScreen(vm: AppViewModel, here: Screen.MediaPlayer) {
    val playback by vm.player.state.collectAsState()
    val item = playback.item?.takeUnless { it is Channel }
    val context = vm.mediaContext
    val neighbours = context.neighbours
    var bar by remember { mutableStateOf(true) }
    var poke by remember { mutableIntStateOf(0) }
    var position by remember { mutableLongStateOf(0L) }
    var length by remember { mutableLongStateOf(0L) }
    var paused by remember { mutableStateOf(false) }
    val root = remember { FocusRequester() }
    val retry = remember { FocusRequester() }
    val buttons = remember { FocusRequester() }
    // The remote is on the bar's buttons rather than on the picture.
    var inButtons by remember { mutableStateOf(false) }
    // Asked to go down to the buttons: they may not be drawn yet.
    var goDown by remember { mutableIntStateOf(0) }
    val failed = playback is PlaybackState.Failed
    val ended = playback is PlaybackState.Ended
    val touch = LocalLayout.current.touch

    fun showBar() {
        bar = true
        poke++
    }

    fun step(by: Int) {
        if (vm.stepEpisode(by)) {
            // The buttons go with the episode left; the picture takes the remote back.
            runCatching { root.requestFocus() }
            showBar()
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            val (at, total) = vm.player.position()
            position = at
            length = total
            paused = vm.player.isPaused
            delay(500)
        }
    }
    LaunchedEffect(poke, bar, paused, inButtons) {
        if (bar && !paused) {
            // Longer with the remote on the buttons: there is something to choose.
            delay(if (inButtons) 8_000 else 4_000)
            if (inButtons) runCatching { root.requestFocus() }
            bar = false
        }
    }
    LaunchedEffect(failed, ended) { runCatching { (if (failed || ended) retry else root).requestFocus() } }
    LaunchedEffect(goDown) {
        if (goDown == 0) return@LaunchedEffect
        // A frame or two for the bar to be there.
        repeat(3) {
            withFrameNanos { }
            if (runCatching { buttons.requestFocus() }.isSuccess) return@LaunchedEffect
        }
    }

    BackHandler {
        if (inButtons) runCatching { root.requestFocus() } else vm.closeMediaPlayer(here)
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown || failed || ended) return@onPreviewKeyEvent false
                val action = RemoteAction.of(e.nativeKeyEvent.keyCode)
                // On the buttons, the D-pad and OK are theirs; Up leaves them.
                if (inButtons) {
                    return@onPreviewKeyEvent when (action) {
                        RemoteAction.UP -> { runCatching { root.requestFocus() }; showBar(); true }
                        RemoteAction.DOWN, RemoteAction.MENU -> { showBar(); true }
                        RemoteAction.LEFT, RemoteAction.RIGHT, RemoteAction.SELECT -> { showBar(); false }
                        RemoteAction.CHANNEL_UP -> { step(+1); true }
                        RemoteAction.CHANNEL_DOWN -> { step(-1); true }
                        else -> false
                    }
                }
                when (action) {
                    RemoteAction.PLAY_PAUSE, RemoteAction.SELECT -> { vm.player.togglePause(); showBar(); true }
                    RemoteAction.PLAY -> { if (vm.player.isPaused) vm.player.togglePause(); showBar(); true }
                    RemoteAction.PAUSE -> { if (!vm.player.isPaused) vm.player.togglePause(); showBar(); true }
                    RemoteAction.LEFT, RemoteAction.REWIND -> { vm.player.seekBy(-10_000); showBar(); true }
                    RemoteAction.RIGHT, RemoteAction.FAST_FORWARD -> { vm.player.seekBy(30_000); showBar(); true }
                    RemoteAction.UP, RemoteAction.MENU -> { showBar(); true }
                    RemoteAction.DOWN -> { showBar(); if (!neighbours.none) goDown++; true }
                    RemoteAction.CHANNEL_UP -> { step(+1); true }
                    RemoteAction.CHANNEL_DOWN -> { step(-1); true }
                    else -> false
                }
            }
            .focusRequester(root)
            .focusable()
            // A finger: tap shows or hides the controls.
            .pointerInput(failed, ended) {
                if (!failed && !ended) detectTapGestures(onTap = { if (bar) bar = false else showBar() })
            },
    ) {
        VideoSurface(vm.player.player, Modifier.fillMaxSize())
        val castingTo by vm.player.castingTo.collectAsState()
        castingTo?.let { CastingNotice(it, Modifier.fillMaxSize()) }

        // Under a finger the middle of the picture is the controls': what is happening goes above them.
        val lift = if (touch) 84.dp else 0.dp
        when (playback) {
            is PlaybackState.Opening -> Centre("Opening…", lift)
            is PlaybackState.Retrying -> (playback as PlaybackState.Retrying).let { Centre("Reconnecting (${it.retry} of ${it.of})…", lift) }
            is PlaybackState.Failed, is PlaybackState.Ended -> {
                val (title, body) = if (playback is PlaybackState.Failed) {
                    Messages.playback((playback as PlaybackState.Failed).reason, live = false).let { it.title to it.body }
                } else {
                    "The end" to listOf(context.under, item?.title.orEmpty()).filter { it.isNotEmpty() }.joinToString(" · ")
                }
                // What comes next is the first thing offered, once an episode is over.
                val next = neighbours.next.takeIf { ended }
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(
                        Modifier.clip(RoundedCornerShape(16.dp)).background(Cobalt.Panel).padding(horizontal = 28.dp, vertical = 22.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(title, style = Cobalt.H2)
                        Text(body, style = Cobalt.Lede, textAlign = TextAlign.Center, modifier = Modifier.widthIn(max = 460.dp).padding(top = 6.dp, bottom = 16.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            if (next != null) Pill("Next: ${next.title}", onClick = { step(+1) }, modifier = Modifier.focusRequester(retry))
                            Pill(
                                if (ended) "Play again" else "Try again",
                                onClick = vm::retry,
                                modifier = if (next == null) Modifier.focusRequester(retry) else Modifier,
                            )
                            Pill("Back", onClick = { vm.closeMediaPlayer(here) })
                        }
                    }
                }
            }
            else -> Unit
        }

        val controls = (bar || paused) && item != null && !failed && !ended
        AnimatedVisibility(
            visible = controls,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            if (item != null) {
                Bar(
                    item, context.under, position, length, paused, neighbours,
                    onStep = ::step,
                    buttons = buttons,
                    onButtonsFocus = { inButtons = it },
                    onSeek = if (touch) ({ to -> vm.player.seekTo(to); position = to; showBar() }) else null,
                )
            }
        }
        if (touch) {
            AnimatedVisibility(visible = controls, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.Center)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                    val seekable = item?.isLive == false
                    if (seekable) RoundButton(Glyph.REWIND, "Back 10 seconds", { vm.player.seekBy(-10_000); showBar() }, caption = "10")
                    RoundButton(
                        if (paused) Glyph.PLAY else Glyph.PAUSE,
                        if (paused) "Play" else "Pause",
                        { vm.player.togglePause(); paused = !paused; showBar() },
                        size = 76.dp,
                    )
                    if (seekable) RoundButton(Glyph.FORWARD, "On 30 seconds", { vm.player.seekBy(30_000); showBar() }, caption = "30")
                }
            }
            AnimatedVisibility(visible = controls, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopStart)) {
                RoundButton(Glyph.BACK, "Back to the list", onClick = { vm.closeMediaPlayer(here) }, modifier = Modifier.padding(Cobalt.screenPadding), size = 44.dp)
            }
        }
    }
}

@Composable
private fun Centre(text: String, lift: androidx.compose.ui.unit.Dp) {
    Box(Modifier.fillMaxSize().padding(bottom = lift * 2), contentAlignment = Alignment.Center) {
        Text(text, fontSize = 17.sp, modifier = Modifier.clip(RoundedCornerShape(18.dp)).background(Cobalt.Panel).padding(horizontal = 18.dp, vertical = 8.dp))
    }
}

/**
 * The title, where playback is, and what the keys do: the player bar, from
 * the bottom. [onSeek] is given on a touch screen, where the line is there
 * to drag. The episodes either side of this one are buttons under the line.
 */
@Composable
private fun Bar(
    item: Playable,
    under: String,
    position: Long,
    length: Long,
    paused: Boolean,
    neighbours: Neighbours,
    onStep: (Int) -> Unit,
    buttons: FocusRequester,
    onButtonsFocus: (Boolean) -> Unit,
    onSeek: ((Long) -> Unit)?,
) {
    val touch = onSeek != null
    Column(
        Modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xD9000000), Color(0xF2000000))))
            .padding(Cobalt.screenPadding)
            .padding(top = 24.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // A finger's pause button already says so, by turning into Play.
            if (!touch) Text(if (paused) "❚❚" else "▶", fontSize = 26.sp, color = Cobalt.AccentBright, modifier = Modifier.padding(end = 16.dp))
            Column(Modifier.weight(1f)) {
                if (under.isNotEmpty()) Text(under, style = Cobalt.Small, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(item.title, fontSize = if (touch) 20.sp else 24.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (item is Catchup) {
            Text(
                "Catch-up · ${item.channel.name} · ${time.day(item.programme.startMillis)} ${time.range(item.programme)}",
                style = Cobalt.Small,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        if (!item.isLive && length > 0) {
            val fraction = (position.toFloat() / length).coerceIn(0f, 1f)
            if (onSeek != null) {
                // Tall enough to hit with a thumb; tap or drag to go there.
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp)
                        .height(28.dp)
                        .pointerInput(length) {
                            detectTapGestures { onSeek(seekTarget(it.x, size.width.toFloat(), length)) }
                        }
                        .pointerInput(length) {
                            detectHorizontalDragGestures { change, _ -> onSeek(seekTarget(change.position.x, size.width.toFloat(), length)) }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    ProgressLine(fraction, Modifier.fillMaxWidth(), height = 6.dp)
                }
            } else {
                ProgressLine(fraction, Modifier.fillMaxWidth().padding(top = 12.dp), height = 5.dp)
            }
            Row(Modifier.padding(top = 6.dp)) {
                Text(formatPosition(position), style = Cobalt.Small, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
                Text("-" + formatPosition((length - position).coerceAtLeast(0)), style = Cobalt.Small, fontFamily = FontFamily.Monospace)
            }
        }
        if (!neighbours.none) {
            Row(
                // Room inside the row for the one in focus to grow: a row that slides cuts off what leaves it.
                Modifier.padding(top = 4.dp).onFocusChanged { onButtonsFocus(it.hasFocus) }.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // Down from the picture lands on what comes next, the likelier wish.
                val first = if (neighbours.next != null) +1 else -1
                neighbours.previous?.let {
                    Pill("⏮  ${it.title}", onClick = { onStep(-1) }, modifier = if (first < 0) Modifier.focusRequester(buttons) else Modifier)
                }
                neighbours.next?.let {
                    Pill("${it.title}  ⏭", onClick = { onStep(+1) }, modifier = if (first > 0) Modifier.focusRequester(buttons) else Modifier)
                }
            }
        }
        if (!touch) {
            Text(
                listOfNotNull(
                    "OK / ▶❚❚ Pause",
                    "◀ ◀◀ Back 10 s".takeUnless { item.isLive },
                    "▶ ▶▶ On 30 s".takeUnless { item.isLive },
                    "▼ Episodes".takeUnless { neighbours.none },
                    "Back  List",
                ).joinToString("     "),
                style = Cobalt.Small.copy(color = Cobalt.Faint),
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}

/** Where a touch at [x] across a bar [width] wide lands in [length] of film. */
internal fun seekTarget(x: Float, width: Float, length: Long): Long {
    if (width <= 0f || length <= 0) return 0
    return ((x / width).coerceIn(0f, 1f) * length).toLong()
}
