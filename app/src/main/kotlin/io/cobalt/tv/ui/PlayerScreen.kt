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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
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
import io.cobalt.stalker.Channel
import io.cobalt.stalker.Programme
import io.cobalt.tv.ActiveSession
import io.cobalt.tv.AppViewModel
import io.cobalt.tv.Messages
import io.cobalt.tv.TimeText
import io.cobalt.tv.ui.components.Pill
import io.cobalt.tv.ui.components.ProgressLine
import io.cobalt.tv.ui.components.VideoSurface
import io.cobalt.tv.ui.components.rememberNow
import io.cobalt.tv.ui.theme.Cobalt
import io.cobalt.tv.ui.components.CastingNotice
import io.cobalt.tv.ui.theme.LocalLayout
import io.cobalt.tv.ui.theme.screenPadding
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.delay

private val time = TimeText()

/**
 * Full screen. Up and Down change channel; OK shows the channel's banner
 * (and hides it); Back hides the banner, then returns to the list with the
 * channel still playing.
 */
@Composable
fun PlayerScreen(vm: AppViewModel, session: ActiveSession) {
    val playback by vm.player.state.collectAsState()
    val channel = playback.channelOrNull()
    var banner by remember { mutableStateOf(true) }
    var bannerShown by remember { mutableIntStateOf(0) }
    val root = remember { FocusRequester() }
    val retry = remember { FocusRequester() }
    val failed = playback is PlaybackState.Failed
    val touch = LocalLayout.current.touch
    // OK held down, which asks to record, rather than pressed, which shows the banner.
    var pressed by remember { mutableStateOf(false) }
    var held by remember { mutableStateOf(false) }
    val jobs by vm.transfers.collectAsState()
    val recording = vm.recordingOf(channel, jobs)
    // The record dialog takes the remote's focus; closing it hands it back.
    val asking = vm.dialog != null
    LaunchedEffect(asking) {
        if (asking) return@LaunchedEffect
        // The key that opened the dialog was let go inside it.
        pressed = false
        held = false
        runCatching { (if (failed) retry else root).requestFocus() }
    }
    // Paused by a finger (a remote has no pause on live TV): the banner stays up.
    var paused by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        while (true) {
            paused = vm.player.isPaused
            delay(300)
        }
    }

    fun showBanner() {
        banner = true
        bannerShown++
    }

    LaunchedEffect(channel?.id) { showBanner() }
    LaunchedEffect(bannerShown, banner, paused) {
        if (banner && !paused) {
            delay(5_000)
            banner = false
        }
    }
    LaunchedEffect(failed) { runCatching { (if (failed) retry else root).requestFocus() } }

    // Back on a remote first puts the banner away; a phone's Back just leaves.
    BackHandler {
        if (banner && !failed && !touch) banner = false else vm.backToBrowse()
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onPreviewKeyEvent { e ->
                val ok = e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.NumPadEnter
                if (ok && e.type == KeyEventType.KeyUp && !failed) {
                    // Only a press that began here, and was not held, is for the banner.
                    if (pressed && !held) { if (banner) banner = false else showBanner() }
                    pressed = false
                    held = false
                    return@onPreviewKeyEvent true
                }
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (e.key) {
                    Key.DirectionUp, Key.ChannelUp -> { vm.zap(+1); true }
                    Key.DirectionDown, Key.ChannelDown -> { vm.zap(-1); true }
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> when {
                        failed -> false
                        e.nativeKeyEvent.repeatCount == 0 -> { pressed = true; held = false; true }
                        // Held: record this channel. The banner is for the press that is let go.
                        e.nativeKeyEvent.repeatCount == 1 && pressed -> { held = true; vm.askRecord(); true }
                        else -> true
                    }
                    Key.Menu -> {
                        if (failed) false else { if (banner) banner = false else showBanner(); true }
                    }
                    Key.DirectionLeft, Key.DirectionRight -> !failed
                    else -> false
                }
            }
            .focusRequester(root)
            .focusable()
            // A finger: tap shows or hides the banner, a swipe up or down changes channel.
            .pointerInput(failed) {
                if (!failed) detectTapGestures(onTap = { if (banner) banner = false else showBanner() })
            }
            .pointerInput(Unit) {
                var travel = 0f
                detectVerticalDragGestures(
                    onDragStart = { travel = 0f },
                    onVerticalDrag = { _, dy -> travel += dy },
                    onDragEnd = {
                        val step = swipeStep(travel, size.height.toFloat())
                        if (step != 0) vm.zap(step)
                    },
                )
            },
    ) {
        VideoSurface(vm.player.player, Modifier.fillMaxSize())
        val castingTo by vm.player.castingTo.collectAsState()
        castingTo?.let { CastingNotice(it, Modifier.fillMaxSize()) }

        when (playback) {
            is PlaybackState.Opening -> Centre { Chip("Tuning…") }
            is PlaybackState.Retrying -> {
                val r = playback as PlaybackState.Retrying
                Centre { Chip("Reconnecting (${r.retry} of ${r.of})…") }
            }
            is PlaybackState.Failed -> {
                val m = Messages.playback((playback as PlaybackState.Failed).reason)
                Centre {
                    Column(
                        Modifier.clip(RoundedCornerShape(16.dp)).background(Cobalt.Panel).padding(horizontal = 28.dp, vertical = 22.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(m.title, style = Cobalt.H2)
                        Text(m.body, style = Cobalt.Lede, textAlign = TextAlign.Center, modifier = Modifier.widthIn(max = 460.dp).padding(top = 6.dp, bottom = 16.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Pill("Try again", onClick = vm::retry, modifier = Modifier.focusRequester(retry))
                            Pill("Channels", onClick = vm::backToBrowse)
                        }
                    }
                }
            }
            else -> if (paused) Centre { Chip("❚❚  Paused") }
        }

        if (recording != null) {
            Text(
                "● REC" + (recording.endsAt?.let { "  until ${time.clock(it)}" } ?: ""),
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = Cobalt.Error,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(Cobalt.screenPadding)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Cobalt.Panel)
                    .padding(horizontal = 12.dp, vertical = 5.dp),
            )
        }

        AnimatedVisibility(
            visible = (banner || paused) && channel != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            if (channel != null) Banner(session, channel, touchControls = if (touch) ({ TouchControls(vm, paused, recording != null, onPause = { vm.player.togglePause(); paused = !paused }, onHide = { banner = false }) }) else null)
        }
    }
}

@Composable
private fun Centre(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { content() }
}

@Composable
private fun Chip(text: String) {
    Text(
        text,
        fontSize = 17.sp,
        modifier = Modifier.clip(RoundedCornerShape(18.dp)).background(Cobalt.Panel).padding(horizontal = 18.dp, vertical = 8.dp),
    )
}

/**
 * The channel's banner, SAND TV's player bar: a dark gradient from the
 * bottom, the title in it, and a blue bar for how far through the
 * programme is.
 */
@Composable
private fun Banner(session: ActiveSession, channel: Channel, touchControls: (@Composable () -> Unit)?) {
    val now = rememberNow(10_000)
    val guide = rememberGuide(session, channel.id)
    val current = guide?.firstOrNull { it.startMillis <= now && now < it.endMillis }
    val next = guide?.firstOrNull { it.startMillis >= (current?.endMillis ?: now) }

    Column(
        Modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xD9000000), Color(0xF2000000))))
            .padding(Cobalt.screenPadding)
            .padding(top = 24.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(channel.number.toString(), fontSize = 34.sp, fontWeight = FontWeight.Bold, color = Cobalt.AccentBright, fontFamily = FontFamily.Monospace)
            ChannelLogo(channel, Modifier.size(70.dp, 44.dp))
            Column(Modifier.weight(1f)) {
                Text(channel.name, fontSize = 24.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(current?.title ?: if (guide == null) " " else "No guide for this channel", fontSize = 17.sp, color = Cobalt.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(time.clock(now), fontSize = 24.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace)
        }
        if (current != null) {
            Spacer(Modifier.padding(top = 12.dp))
            ProgressLine(current.progress(now), Modifier.fillMaxWidth(), height = 5.dp)
            Row(Modifier.padding(top = 6.dp)) {
                Text(time.range(current), style = Cobalt.Small, modifier = Modifier.weight(1f))
                Text(time.remaining(current, now), style = Cobalt.Small)
            }
        }
        Row(Modifier.padding(top = 8.dp)) {
            if (next != null) {
                Text("Next ${time.clock(next.startMillis)}  ", style = Cobalt.Small)
                Text(next.title, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            } else {
                Spacer(Modifier.weight(1f))
            }
            if (touchControls == null) {
                Text("▲▼ Channel    OK Hide    Hold OK Record    ▶❚❚ Last channel    ≡ Settings    Back List", style = Cobalt.Small.copy(color = Cobalt.Faint))
            }
        }
        touchControls?.invoke()
    }
}

/** The banner's buttons on a touch screen, for what the remote's keys do on a TV. */
@Composable
private fun TouchControls(vm: AppViewModel, paused: Boolean, recording: Boolean, onPause: () -> Unit, onHide: () -> Unit) {
    Row(
        Modifier.padding(top = 12.dp).horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Pill(if (paused) "▶ Play" else "❚❚ Pause", onClick = onPause)
        Pill("■ Stop", onClick = vm::stopWatching)
        Pill(if (recording) "● Recording" else "● Record", onClick = { vm.askRecord() })
        Pill("▲ Next", onClick = { vm.zap(+1) })
        Pill("▼ Previous", onClick = { vm.zap(-1) })
        Pill("⟲ Last", onClick = vm::recall)
        Pill("Guide", onClick = { vm.openGuide() })
        Pill("Channels", onClick = vm::backToBrowse)
        Pill("Hide", onClick = onHide)
    }
}

/**
 * A vertical swipe over [height] as a channel step: up (negative travel) is
 * the next channel, down the previous; under a tenth of the screen is no swipe.
 */
internal fun swipeStep(travel: Float, height: Float): Int = when {
    height <= 0f || kotlin.math.abs(travel) < height / 10f -> 0
    travel < 0f -> +1
    else -> -1
}
