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
 * skip back 10 s and on 30 s; ▲ ▼ show the bar; Back leaves, remembering
 * where it was. The bar hides itself after a few seconds of playing.
 */
private val time = TimeText()

@Composable
fun MediaPlayerScreen(vm: AppViewModel, here: Screen.MediaPlayer) {
    val playback by vm.player.state.collectAsState()
    val item = playback.item?.takeUnless { it is Channel }
    var bar by remember { mutableStateOf(true) }
    var poke by remember { mutableIntStateOf(0) }
    var position by remember { mutableLongStateOf(0L) }
    var length by remember { mutableLongStateOf(0L) }
    var paused by remember { mutableStateOf(false) }
    val root = remember { FocusRequester() }
    val retry = remember { FocusRequester() }
    val failed = playback is PlaybackState.Failed
    val ended = playback is PlaybackState.Ended

    fun showBar() {
        bar = true
        poke++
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
    LaunchedEffect(poke, bar, paused) {
        if (bar && !paused) {
            delay(4_000)
            bar = false
        }
    }
    LaunchedEffect(failed, ended) { runCatching { (if (failed || ended) retry else root).requestFocus() } }

    BackHandler { vm.closeMediaPlayer(here) }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown || failed || ended) return@onPreviewKeyEvent false
                when (RemoteAction.of(e.nativeKeyEvent.keyCode)) {
                    RemoteAction.PLAY_PAUSE, RemoteAction.SELECT -> { vm.player.togglePause(); showBar(); true }
                    RemoteAction.PLAY -> { if (vm.player.isPaused) vm.player.togglePause(); showBar(); true }
                    RemoteAction.PAUSE -> { if (!vm.player.isPaused) vm.player.togglePause(); showBar(); true }
                    RemoteAction.LEFT, RemoteAction.REWIND -> { vm.player.seekBy(-10_000); showBar(); true }
                    RemoteAction.RIGHT, RemoteAction.FAST_FORWARD -> { vm.player.seekBy(30_000); showBar(); true }
                    RemoteAction.UP, RemoteAction.DOWN, RemoteAction.MENU -> { showBar(); true }
                    else -> false
                }
            }
            .focusRequester(root)
            .focusable()
            // A finger: tap shows or hides the bar.
            .pointerInput(failed, ended) {
                if (!failed && !ended) detectTapGestures(onTap = { if (bar) bar = false else showBar() })
            },
    ) {
        VideoSurface(vm.player.player, Modifier.fillMaxSize())
        val castingTo by vm.player.castingTo.collectAsState()
        castingTo?.let { CastingNotice(it, Modifier.fillMaxSize()) }

        when (playback) {
            is PlaybackState.Opening -> Centre("Opening…")
            is PlaybackState.Retrying -> (playback as PlaybackState.Retrying).let { Centre("Reconnecting (${it.retry} of ${it.of})…") }
            is PlaybackState.Failed, is PlaybackState.Ended -> {
                val (title, body) = if (playback is PlaybackState.Failed) {
                    Messages.playback((playback as PlaybackState.Failed).reason, live = false).let { it.title to it.body }
                } else {
                    "The end" to (item?.title ?: "")
                }
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(
                        Modifier.clip(RoundedCornerShape(16.dp)).background(Cobalt.Panel).padding(horizontal = 28.dp, vertical = 22.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(title, style = Cobalt.H2)
                        Text(body, style = Cobalt.Lede, textAlign = TextAlign.Center, modifier = Modifier.widthIn(max = 460.dp).padding(top = 6.dp, bottom = 16.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Pill(if (ended) "Play again" else "Try again", onClick = vm::retry, modifier = Modifier.focusRequester(retry))
                            Pill("Back", onClick = { vm.closeMediaPlayer(here) })
                        }
                    }
                }
            }
            else -> Unit
        }

        AnimatedVisibility(
            visible = (bar || paused) && item != null && !failed && !ended,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            if (item != null) {
                Bar(
                    item, position, length, paused,
                    touch = if (LocalLayout.current.touch) {
                        TouchBar(
                            onPause = { vm.player.togglePause(); showBar() },
                            onSkip = { by -> vm.player.seekBy(by); showBar() },
                            onSeek = { to -> vm.player.seekTo(to); position = to; showBar() },
                            onBack = { vm.closeMediaPlayer(here) },
                        )
                    } else {
                        null
                    },
                )
            }
        }
    }
}

@Composable
private fun Centre(text: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text, fontSize = 17.sp, modifier = Modifier.clip(RoundedCornerShape(18.dp)).background(Cobalt.Panel).padding(horizontal = 18.dp, vertical = 8.dp))
    }
}

/** The title, where playback is, and the keys: the player bar, from the bottom. */
@Composable
private fun Bar(item: Playable, position: Long, length: Long, paused: Boolean, touch: TouchBar?) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xD9000000), Color(0xF2000000))))
            .padding(Cobalt.screenPadding)
            .padding(top = 24.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (paused) "❚❚" else "▶", fontSize = 26.sp, color = Cobalt.AccentBright, modifier = Modifier.padding(end = 16.dp))
            Text(item.title, fontSize = 24.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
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
            if (touch != null) {
                // Tall enough to hit with a thumb; tap or drag to go there.
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp)
                        .height(28.dp)
                        .pointerInput(length) {
                            detectTapGestures { touch.onSeek(seekTarget(it.x, size.width.toFloat(), length)) }
                        }
                        .pointerInput(length) {
                            detectHorizontalDragGestures { change, _ -> touch.onSeek(seekTarget(change.position.x, size.width.toFloat(), length)) }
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
        if (touch != null) {
            Row(Modifier.padding(top = 10.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (!item.isLive) Pill("⟲ 10 s", onClick = { touch.onSkip(-10_000) })
                Pill(if (paused) "▶ Play" else "❚❚ Pause", onClick = touch.onPause)
                if (!item.isLive) Pill("30 s ⟳", onClick = { touch.onSkip(30_000) })
                Pill("Back", onClick = touch.onBack)
            }
        } else {
            Text(
                if (item.isLive) "OK / ▶❚❚ Pause     Back  List" else "OK / ▶❚❚ Pause     ◀ ◀◀ Back 10 s     ▶ ▶▶ On 30 s     Back  List",
                style = Cobalt.Small.copy(color = Cobalt.Faint),
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}

/** What the bar's buttons do on a touch screen. */
private class TouchBar(
    val onPause: () -> Unit,
    val onSkip: (Long) -> Unit,
    val onSeek: (Long) -> Unit,
    val onBack: () -> Unit,
)

/** Where a touch at [x] across a bar [width] wide lands in [length] of film. */
internal fun seekTarget(x: Float, width: Float, length: Long): Long {
    if (width <= 0f || length <= 0) return 0
    return ((x / width).coerceIn(0f, 1f) * length).toLong()
}
