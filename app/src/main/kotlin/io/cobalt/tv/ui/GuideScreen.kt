package io.cobalt.tv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import io.cobalt.stalker.Channel
import io.cobalt.stalker.Programme
import io.cobalt.tv.AppViewModel
import io.cobalt.tv.GuideBrowser
import io.cobalt.tv.GuideUi
import io.cobalt.tv.Messages
import io.cobalt.tv.TimeText
import io.cobalt.tv.ui.components.Brand
import io.cobalt.tv.ui.components.ButtonStyle
import io.cobalt.tv.ui.components.CobaltButton
import io.cobalt.tv.ui.components.CobaltSurface
import io.cobalt.tv.ui.components.CobaltTab
import io.cobalt.tv.ui.components.ProgressLine
import io.cobalt.tv.ui.components.rememberNow
import io.cobalt.tv.ui.components.RemoteHint
import io.cobalt.tv.ui.theme.Cobalt
import io.cobalt.tv.ui.theme.LocalLayout
import io.cobalt.tv.ui.theme.screenPadding

private val time = TimeText()

/**
 * The full guide: the channels of the genre on show down the left; on the
 * right, the focused channel's day, the days it can be shown for above it.
 * OK on a programme on now watches the channel; on one that is over, plays
 * it back if the channel keeps it; hold OK on one under way to start it from
 * the beginning.
 */
@Composable
fun GuideScreen(vm: AppViewModel, browser: GuideBrowser) {
    val ui by browser.ui.collectAsState()
    val channels by vm.channelsInGenre.collectAsState()
    val now = rememberNow()
    // Focus starts on the channel, and moves to what is on now once its day
    // is in: the first time only, so scrolling channels leaves it be.
    // A finger moves no focus, so there is nothing to land.
    val layout = LocalLayout.current
    var landed by remember { mutableStateOf(layout.touch) }
    BackHandler { vm.closeGuide() }

    if (layout.compact) {
        CompactGuide(vm, browser, ui, channels, now, landed, onLanded = { landed = true })
        return
    }

    Column(Modifier.fillMaxSize().background(Cobalt.Bg).padding(Cobalt.screenPadding)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            Brand()
            Text("Guide", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            CobaltButton("Search", onClick = vm::openSearch, style = ButtonStyle.Ghost)
            Text(time.clock(now), fontSize = 20.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace, maxLines = 1, softWrap = false)
        }
        Spacer(Modifier.height(14.dp))
        val shown = ui
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            GuideChannels(
                channels = channels.ifEmpty { listOfNotNull(shown?.channel) },
                selected = shown?.channel,
                onFocus = browser::show,
                modifier = Modifier.width(260.dp).fillMaxHeight(),
            )
            if (shown != null) {
                Day(vm, browser, shown, now, land = !landed, onLanded = { landed = true }, Modifier.weight(1f).fillMaxHeight())
            }
        }
        RemoteHint("OK  Watch / play back     Hold OK  From the start     ◀  Channels     Back  Live TV")
    }
}

/**
 * The guide on a phone: the channels as chips to swipe through above the
 * day, which takes the rest of the screen. Tap a programme to watch or play
 * it back; hold it to start it from the beginning.
 */
@Composable
private fun CompactGuide(
    vm: AppViewModel,
    browser: GuideBrowser,
    ui: GuideUi?,
    channels: List<Channel>,
    now: Long,
    landed: Boolean,
    onLanded: () -> Unit,
) {
    Column(Modifier.fillMaxSize().background(Cobalt.Bg).padding(Cobalt.screenPadding)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Brand(size = 24.dp, fontSize = 17)
            Text("Guide", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            CobaltButton("Search", onClick = vm::openSearch, style = ButtonStyle.Ghost, compact = true)
            CobaltButton("Live TV", onClick = vm::closeGuide, style = ButtonStyle.Ghost, compact = true)
        }
        val shown = channels.ifEmpty { listOfNotNull(ui?.channel) }
        val chips = rememberLazyListState()
        LaunchedEffect(Unit) {
            val at = shown.indexOfFirst { it.id == ui?.channel?.id }
            if (at > 1) chips.scrollToItem(at - 1)
        }
        LazyRow(
            Modifier.padding(top = 8.dp),
            state = chips,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = PaddingValues(vertical = 4.dp),
        ) {
            items(shown, key = { it.id }) { channel ->
                CobaltTab(
                    "${channel.number}  ${channel.name}" + if (channel.catchupDays > 0) "  ⟲" else "",
                    selected = channel.id == ui?.channel?.id,
                    onClick = { browser.show(channel) },
                )
            }
        }
        if (ui != null) {
            Day(vm, browser, ui, now, land = !landed, onLanded = onLanded, Modifier.weight(1f).fillMaxWidth().padding(top = 8.dp))
        }
    }
}

@Composable
private fun GuideChannels(channels: List<Channel>, selected: Channel?, onFocus: (Channel) -> Unit, modifier: Modifier) {
    val state = rememberLazyListState()
    val start = remember { FocusRequester() }
    val startId = remember { selected?.id }
    val touch = LocalLayout.current.touch
    LaunchedEffect(Unit) {
        val at = channels.indexOfFirst { it.id == startId }
        if (at > 3) state.scrollToItem(at - 3)
        withFrameNanos { }
        if (!touch) runCatching { start.requestFocus() }
    }
    LazyColumn(modifier, state = state, verticalArrangement = Arrangement.spacedBy(4.dp), contentPadding = PaddingValues(4.dp)) {
        items(channels, key = { it.id }) { channel ->
            val isSelected = channel.id == selected?.id
            CobaltSurface(
                onClick = { onFocus(channel) },
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (channel.id == startId) Modifier.focusRequester(start) else Modifier)
                    .onFocusChanged { if (it.isFocused) onFocus(channel) },
                container = if (isSelected) Cobalt.Raised else Cobalt.Surface,
                border = if (isSelected) Cobalt.Accent else Cobalt.Border,
                focusedScale = 1.02f,
            ) {
                Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(channel.number.toString(), fontFamily = FontFamily.Monospace, fontSize = 15.sp, color = Cobalt.Muted, modifier = Modifier.width(40.dp))
                    ChannelLogo(channel, Modifier.size(40.dp, 26.dp))
                    Text(
                        channel.name,
                        fontSize = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(start = 10.dp),
                    )
                    if (channel.catchupDays > 0) Text("⟲", fontSize = 15.sp, color = Cobalt.AccentBright, modifier = Modifier.padding(start = 6.dp))
                }
            }
        }
    }
}

@Composable
private fun Day(
    vm: AppViewModel,
    browser: GuideBrowser,
    ui: GuideUi,
    now: Long,
    land: Boolean,
    onLanded: () -> Unit,
    modifier: Modifier,
) {
    var focused by remember(ui.channel.id, ui.day) { mutableStateOf<Programme?>(null) }
    val list = rememberLazyListState()
    val onNow = remember { FocusRequester() }
    val programmes = ui.programmes.orEmpty()
    // Today at what is on; a day gone by at its start; a day ahead at its first.
    val landOn = ui.onNow(now) ?: programmes.firstOrNull { it.endMillis > now } ?: programmes.firstOrNull()

    LaunchedEffect(ui.channel.id, ui.day, ui.programmes != null) {
        val at = programmes.indexOf(landOn)
        if (at < 0) return@LaunchedEffect
        list.scrollToItem((at - 2).coerceAtLeast(0))
        if (land) {
            withFrameNanos { }
            if (runCatching { onNow.requestFocus() }.isSuccess) onLanded()
        }
    }

    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${ui.channel.number}  ${ui.channel.name}",
                style = Cobalt.H2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                if (ui.channel.catchupDays > 0) "Catch-up: ${ui.channel.catchupDays} days" else "No catch-up",
                style = Cobalt.Small,
            )
        }
        // The day on show in view, even when it is the last of several.
        val days = rememberLazyListState()
        LaunchedEffect(ui.day) {
            val at = ui.days.indexOf(ui.day)
            if (at >= 0) days.animateScrollToItem(at)
        }
        LazyRow(
            Modifier.padding(top = 8.dp, bottom = 8.dp),
            state = days,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(4.dp),
        ) {
            items(ui.days, key = { it.toEpochDay() }) { day ->
                CobaltTab(time.dayLabel(day, ui.today), selected = day == ui.day, onClick = { browser.selectDay(day) })
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                ui.loading -> Text("Fetching the guide…", style = Cobalt.Lede, modifier = Modifier.padding(8.dp))
                ui.error != null -> Column(Modifier.padding(8.dp)) {
                    val m = Messages.portal(ui.error)
                    Text(m.title, style = Cobalt.H2)
                    Text(m.body, style = Cobalt.Lede, modifier = Modifier.padding(top = 6.dp, bottom = 12.dp))
                    CobaltButton("Try again", onClick = browser::retry)
                }
                programmes.isEmpty() -> Text("The portal has no guide for this day.", style = Cobalt.Lede, modifier = Modifier.padding(8.dp))
                else -> LazyColumn(state = list, verticalArrangement = Arrangement.spacedBy(4.dp), contentPadding = PaddingValues(4.dp)) {
                    itemsIndexed(programmes, key = { _, p -> p.startMillis }) { _, p ->
                        ProgrammeRow(
                            programme = p,
                            now = now,
                            catchup = ui.channel.catchupDays > 0,
                            modifier = (if (p == landOn) Modifier.focusRequester(onNow) else Modifier)
                                .onFocusChanged { if (it.isFocused) focused = p },
                            onClick = { vm.activateProgramme(ui.channel, p) },
                            onLongClick = { vm.playFromStart(ui.channel, p) },
                        )
                    }
                }
            }
        }
        val about = focused ?: landOn
        if (about?.description != null) {
            Text(
                about.description!!,
                style = Cobalt.Small.copy(lineHeight = 18.sp),
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .padding(top = 8.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(Cobalt.Surface)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun ProgrammeRow(
    programme: Programme,
    now: Long,
    catchup: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val live = programme.startMillis <= now && now < programme.endMillis
    val over = programme.endMillis <= now
    val replay = catchup && programme.replayable(now)
    CobaltSurface(
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = modifier.fillMaxWidth(),
        container = if (live) Cobalt.Raised else Cobalt.Surface,
        border = if (live) Cobalt.Accent else Cobalt.Border,
        focusedScale = 1.02f,
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    time.range(programme),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 14.sp,
                    maxLines = 1,
                    softWrap = false,
                    color = if (live) Cobalt.AccentBright else Cobalt.Muted,
                    modifier = Modifier.width(if (LocalLayout.current.compact) 122.dp else 130.dp),
                )
                Text(
                    programme.title,
                    fontSize = 16.sp,
                    fontWeight = if (live) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (over && !replay) Cobalt.Muted else Cobalt.Text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                when {
                    live -> GuideTag("ON NOW", strong = true)
                    replay -> CatchupMark()
                }
            }
            if (live) ProgressLine(programme.progress(now), Modifier.fillMaxWidth().padding(top = 6.dp), height = 3.dp)
        }
    }
}

/** ⟲: can be played back. */
@Composable
private fun CatchupMark() {
    GuideTag("⟲ Catch-up")
}

@Composable
private fun GuideTag(text: String, strong: Boolean = false) {
    Text(
        text,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        color = if (strong) Cobalt.Ink else Cobalt.AccentBright,
        modifier = Modifier
            .padding(start = 8.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (strong) Cobalt.Accent else Cobalt.Raised)
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}
