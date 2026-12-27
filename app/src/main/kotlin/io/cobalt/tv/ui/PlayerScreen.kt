package io.cobalt.tv.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import io.cobalt.player.PlaybackState
import io.cobalt.stalker.Channel
import io.cobalt.tv.ActiveSession
import io.cobalt.tv.AppViewModel
import io.cobalt.tv.Messages
import io.cobalt.tv.TimeText
import io.cobalt.tv.ui.components.CobaltSurface
import io.cobalt.tv.ui.components.Glyph
import io.cobalt.tv.ui.components.Icon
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
 * (and hides it); ≡ Menu opens the categories, to change which list Up and
 * Down step through; Back hides the banner, then returns to the list with
 * the channel still playing.
 *
 * Under a finger a tap shows the controls instead: previous, pause and next
 * in the middle of the picture, the way back at its top, and the rest under
 * the banner.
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
    val asking = vm.dialog != null || vm.categorySheet != null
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
        VideoSurface(vm.player.player, Modifier.fillMaxSize(), onStill = vm::keepStill)
        val castingTo by vm.player.castingTo.collectAsState()
        castingTo?.let { CastingNotice(it, Modifier.fillMaxSize()) }

        val lift = if (touch) 84.dp else 0.dp
        when (playback) {
            // Under a finger the middle of the picture is the controls': what is happening goes above them.
            is PlaybackState.Opening -> Centre(lift) { Chip("Tuning…") }
            is PlaybackState.Retrying -> {
                val r = playback as PlaybackState.Retrying
                Centre(lift) { Chip("Reconnecting (${r.retry} of ${r.of})…") }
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
            // A finger's pause button already says so, by turning into Play.
            else -> if (paused && !touch) Centre { Chip("❚❚  Paused") }
        }

        val controls = (banner || paused) && channel != null
        if (recording != null) {
            Text(
                "● REC" + (recording.endsAt?.let { "  until ${time.clock(it)}" } ?: ""),
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = Cobalt.Error,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(Cobalt.screenPadding)
                    // Beside the way back, when a finger has that showing.
                    .padding(start = if (touch) 60.dp else 0.dp, top = if (touch) 8.dp else 0.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Cobalt.Panel)
                    .padding(horizontal = 12.dp, vertical = 5.dp),
            )
        }

        AnimatedVisibility(
            visible = controls,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            if (channel != null) {
                val favourites by vm.favouriteIds.collectAsState()
                Banner(
                    session,
                    channel,
                    favourite = channel.id in favourites,
                    place = vm.placeInList(channel),
                    touchControls = if (touch) ({ TouchControls(vm, channel, channel.id in favourites, recording != null) }) else null,
                )
            }
        }
        if (touch) {
            AnimatedVisibility(visible = controls && !failed, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.Center)) {
                Transport(
                    paused,
                    onPrevious = { vm.zap(-1); showBanner() },
                    onPause = { vm.player.togglePause(); paused = !paused; showBanner() },
                    onNext = { vm.zap(+1); showBanner() },
                )
            }
            AnimatedVisibility(visible = controls, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopStart)) {
                RoundButton(Glyph.BACK, "Back to channels", onClick = vm::backToBrowse, modifier = Modifier.padding(Cobalt.screenPadding), size = 44.dp)
            }
        }
    }
}

@Composable
private fun Centre(lift: Dp = 0.dp, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().padding(bottom = lift * 2), contentAlignment = Alignment.Center) { content() }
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
private fun Banner(
    session: ActiveSession,
    channel: Channel,
    favourite: Boolean,
    /** Where the channel is in the list it was picked from: 3 of 24. */
    place: Pair<Int, Int>?,
    touchControls: (@Composable () -> Unit)?,
) {
    val now = rememberNow(10_000)
    val guide = rememberGuide(session, channel.id)
    val current = guide?.firstOrNull { it.startMillis <= now && now < it.endMillis }
    val next = guide?.firstOrNull { it.startMillis >= (current?.endMillis ?: now) }
    val compact = LocalLayout.current.compact

    Column(
        Modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xD9000000), Color(0xF2000000))))
            .padding(Cobalt.screenPadding)
            .padding(top = 24.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 16.dp)) {
            Text(channel.number.toString(), fontSize = if (compact) 26.sp else 34.sp, fontWeight = FontWeight.Bold, color = Cobalt.AccentBright, fontFamily = FontFamily.Monospace)
            ChannelLogo(channel, if (compact) Modifier.size(54.dp, 34.dp) else Modifier.size(70.dp, 44.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(channel.name, fontSize = if (compact) 19.sp else 24.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    if (favourite) Text("★", fontSize = if (compact) 16.sp else 20.sp, color = Cobalt.Warn)
                }
                Text(current?.title ?: if (guide == null) " " else "No guide for this channel", fontSize = if (compact) 15.sp else 17.sp, color = Cobalt.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(time.clock(now), fontSize = if (compact) 18.sp else 24.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace)
                if (place != null) Text("${place.first} of ${place.second}", style = Cobalt.Small, maxLines = 1, softWrap = false)
            }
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
                Text("▲▼ Channel    OK Hide    Hold OK Record    ▶❚❚ Last channel    ≡ Categories    Back List", style = Cobalt.Small.copy(color = Cobalt.Faint))
            }
        }
        touchControls?.invoke()
    }
}

/**
 * Under the banner on a touch screen, what the remote's other keys do on a
 * TV. Changing channel and pausing are in the middle of the picture
 * ([Transport]); a swipe up or down changes channel too.
 */
@Composable
private fun TouchControls(vm: AppViewModel, channel: Channel, favourite: Boolean, recording: Boolean) {
    Row(
        Modifier.padding(top = 12.dp).horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Pill(if (favourite) "★ Favourite" else "☆ Favourite", onClick = { vm.toggleFavourite(channel) })
        Pill(if (recording) "● Recording" else "● Record", onClick = { vm.askRecord() })
        Pill("⟲ Last", onClick = vm::recall)
        Pill("Guide", onClick = { vm.openGuide() })
        Pill("■ Stop", onClick = vm::stopWatching)
    }
}

/** Previous channel, pause, next channel: in the middle of the picture, a thumb's reach from either edge. */
@Composable
private fun Transport(paused: Boolean, onPrevious: () -> Unit, onPause: () -> Unit, onNext: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(28.dp)) {
        RoundButton(Glyph.PREVIOUS, "Previous channel", onPrevious)
        RoundButton(if (paused) Glyph.PLAY else Glyph.PAUSE, if (paused) "Play" else "Pause", onPause, size = 76.dp)
        RoundButton(Glyph.NEXT, "Next channel", onNext)
    }
}

/** A round button over the picture, with a drawn sign rather than a word; [caption] is a few characters under the sign. */
@Composable
internal fun RoundButton(glyph: Glyph, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = 58.dp, caption: String? = null) {
    CobaltSurface(
        onClick = onClick,
        modifier = modifier.semantics { contentDescription = label },
        shape = CircleShape,
        container = Color(0x99000000),
        focusedContainer = Cobalt.AccentBright,
        border = Color(0x55FFFFFF),
        focusedScale = 1.05f,
    ) {
        Box(Modifier.size(size), contentAlignment = Alignment.Center) {
            if (caption == null) {
                Icon(glyph, size = size * 0.42f, tint = Cobalt.Text)
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(glyph, size = size * 0.34f, tint = Cobalt.Text)
                    Text(caption, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                }
            }
        }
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
