package io.cobalt.tv.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.ScrollState
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.max
import io.cobalt.tv.ActiveSession
import io.cobalt.tv.GridCell
import io.cobalt.tv.GridGuide
import io.cobalt.tv.GridWindow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import io.cobalt.tv.ui.components.CobaltButton
import io.cobalt.tv.ui.components.CobaltSurface
import io.cobalt.tv.ui.components.CobaltTab
import io.cobalt.tv.ui.components.freshPresses
import io.cobalt.tv.ui.components.ProgressLine
import io.cobalt.tv.ui.components.rememberNow
import io.cobalt.tv.ui.theme.Cobalt
import io.cobalt.tv.ui.theme.LocalLayout

private val time = TimeText()

/**
 * The guide, set out one of two ways, as last chosen.
 *
 * All channels: the channels of the genre on show down the side and the next
 * few hours across, every programme a box as wide as it is long. OK on what
 * is on now watches the channel; hold OK opens that channel's day.
 *
 * One channel: the channels down the left; on the right, the focused
 * channel's day, the days it can be shown for above it. OK on a programme on
 * now watches the channel; on one that is over, plays it back if the channel
 * keeps it; hold OK on one under way to start it from the beginning.
 */
@Composable
fun GuideScreen(vm: AppViewModel, browser: GuideBrowser) {
    val session = vm.session ?: return
    val ui by browser.ui.collectAsState()
    val channels by vm.channelsInGenre.collectAsState()
    val shelf by vm.liveShelf.collectAsState()
    val now = rememberNow()
    // Focus starts on the channel, and moves to what is on now once its day
    // is in: the first time only, so scrolling channels leaves it be.
    // A finger moves no focus, so there is nothing to land.
    val layout = LocalLayout.current
    // A wide screen has the room for every channel at once; a phone starts with one.
    val gridView = vm.guideGrid ?: !layout.compact
    var landed by remember(gridView) { mutableStateOf(layout.touch) }
    BackHandler { vm.closeGuide() }

    val shown = channels.ifEmpty { listOfNotNull(ui?.channel) }
    // Whose guide this is: the list chosen on Live TV.
    val list = (shelf.find(vm.selectedGenreId)?.title ?: "All") + "  ·  " + channelCount(shown.size)

    AppShell(
        vm, session, Destination.GUIDE,
        hint = if (gridView) {
            "OK  Watch     Hold OK  The channel's day     ▲  All channels / One channel     Back  Live TV"
        } else {
            "OK  Watch / play back     Hold OK  From the start     ◀  Channels     Back  Live TV"
        },
    ) {
        // Which way the guide is set out, and whose channels these are.
        Row(
            Modifier.padding(top = if (layout.compact) 8.dp else 0.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            CobaltTab("All channels", selected = gridView, onClick = { vm.showGuideGrid(true) })
            CobaltTab("One channel", selected = !gridView, onClick = { vm.showGuideGrid(false) })
            Text(list, style = Cobalt.Small, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End, modifier = Modifier.weight(1f).padding(start = 8.dp))
        }
        val grid = vm.grid
        if (gridView && grid != null) {
            GuideGrid(vm, session, grid, shown, startAt = ui?.channel, now = now)
            return@AppShell
        }
        if (layout.compact) {
            CompactGuide(vm, browser, ui, shown, now, landed, onLanded = { landed = true })
            return@AppShell
        }
        val day = ui
        // Reached by holding OK on the grid, with the key still down: letting go is not a press of a programme here.
        Row(Modifier.weight(1f).freshPresses(), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            Column(Modifier.width(260.dp).fillMaxHeight()) {
                GuideChannels(
                    channels = shown,
                    selected = day?.channel,
                    onFocus = browser::show,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
            }
            if (day != null) {
                Day(vm, browser, day, now, land = !landed, onLanded = { landed = true }, Modifier.weight(1f).fillMaxHeight())
            }
        }
    }
}

/**
 * The guide on a phone: the channels as chips to swipe through above the
 * day, which takes the rest of the screen. Tap a programme to watch or play
 * it back; hold it to start it from the beginning.
 */
@Composable
private fun ColumnScope.CompactGuide(
    vm: AppViewModel,
    browser: GuideBrowser,
    ui: GuideUi?,
    shown: List<Channel>,
    now: Long,
    landed: Boolean,
    onLanded: () -> Unit,
) {
    val chips = rememberLazyListState()
    LaunchedEffect(Unit) {
        val at = shown.indexOfFirst { it.id == ui?.channel?.id }
        if (at > 1) chips.scrollToItem(at - 1)
    }
    LazyRow(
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

/**
 * Every channel against the clock: a row a channel, and across it the next
 * few hours, each programme a box as wide as it is long, and what is on now
 * filled along its foot as far as now. On a TV the hours fit the screen; on a phone they are wider
 * than it and every row slides together.
 *
 * A row is drawn from the whole guide once the portal has sent it, and until
 * then, or where the portal has none, from the channel's own now and next.
 */
@Composable
private fun ColumnScope.GuideGrid(vm: AppViewModel, session: ActiveSession, grid: GridGuide, channels: List<Channel>, startAt: Channel?, now: Long) {
    val ui by grid.ui.collectAsState()
    val layout = LocalLayout.current
    // Asked on opening, and then as the clock moves the window on or the answer grows old.
    LaunchedEffect(now / 60_000, channels.size) { grid.refresh(channels.size) }
    val window = ui.window
    val rows = rememberLazyListState()
    val slide = rememberScrollState()
    val landing = remember { FocusRequester() }
    // Where the remote starts: what is on now on the channel playing, or the guide was last at.
    val startId = remember { startAt?.id?.takeIf { id -> channels.any { it.id == id } } ?: channels.firstOrNull()?.id }
    var landed by remember { mutableStateOf(layout.touch) }
    LaunchedEffect(channels.isNotEmpty()) {
        val at = channels.indexOfFirst { it.id == startId }
        if (at < 0) return@LaunchedEffect
        rows.scrollToItem((at - 2).coerceAtLeast(0))
        if (landed) return@LaunchedEffect
        // A frame or two for the row to be there.
        repeat(3) {
            withFrameNanos { }
            if (runCatching { landing.requestFocus() }.isSuccess) {
                landed = true
                return@LaunchedEffect
            }
        }
    }

    val nameWidth = if (layout.compact) 108.dp else 196.dp
    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
        val room = maxWidth - nameWidth
        // No narrower than a programme's name needs: three hours fit a TV, and slide on a phone.
        val timeline = max(room, MIN_HOUR_WIDTH * (window.lengthMillis / 3_600_000f))
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when {
                        ui.programmes != null -> time.day(now)
                        ui.loading -> "Fetching the guide…"
                        else -> "Now and next only"
                    },
                    style = Cobalt.Small,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.width(nameWidth).padding(start = 6.dp),
                )
                Box(Modifier.width(room).horizontalScroll(slide)) {
                    Box(Modifier.width(timeline).height(22.dp)) {
                        window.ticks().forEach { tick ->
                            Text(
                                time.clock(tick),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 13.sp,
                                color = Cobalt.Muted,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.offset(x = timeline * window.fraction(tick) + 4.dp),
                            )
                        }
                    }
                }
            }
            if (channels.isEmpty()) {
                Text("No channels in this list.", style = Cobalt.Lede, modifier = Modifier.padding(8.dp))
            }
            LazyColumn(state = rows, verticalArrangement = Arrangement.spacedBy(4.dp), contentPadding = PaddingValues(vertical = 4.dp)) {
                items(channels, key = { it.id }) { channel ->
                    GridRow(
                        vm, session, channel,
                        whole = ui.programmes?.get(channel.id),
                        window = window,
                        now = now,
                        nameWidth = nameWidth,
                        room = room,
                        timeline = timeline,
                        slide = slide,
                        landing = landing.takeIf { channel.id == startId },
                    )
                }
            }
        }
    }
}

/** How wide an hour of the grid is at the least: narrower, and a half-hour programme has no room for its name. */
private val MIN_HOUR_WIDTH = 200.dp
private val GRID_ROW_HEIGHT = 46.dp

@Composable
private fun GridRow(
    vm: AppViewModel,
    session: ActiveSession,
    channel: Channel,
    /** The channel's programmes from the whole guide; null where there are none or it has not come. */
    whole: List<io.cobalt.stalker.Programme>?,
    window: GridWindow,
    now: Long,
    nameWidth: Dp,
    room: Dp,
    timeline: Dp,
    slide: ScrollState,
    /** Where the remote lands in the grid, if it is on this row: on what is on now. */
    landing: FocusRequester?,
) {
    val nowNext = rememberGuide(session, channel.id)
    val programmes = whole ?: nowNext
    val cells = remember(programmes, window) { window.cells(programmes.orEmpty()) }
    val compact = LocalLayout.current.compact
    Row(Modifier.height(GRID_ROW_HEIGHT), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.width(nameWidth).padding(start = 6.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(channel.number.toString(), fontFamily = FontFamily.Monospace, fontSize = 14.sp, color = Cobalt.Muted, maxLines = 1, softWrap = false, modifier = Modifier.width(if (compact) 34.dp else 40.dp))
            if (!compact) ChannelLogo(channel, Modifier.padding(end = 8.dp).size(36.dp, 24.dp))
            Text(channel.name, fontSize = if (compact) 13.sp else 15.sp, lineHeight = 16.sp, maxLines = if (compact) 2 else 1, overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.width(room).horizontalScroll(slide)) {
            Box(Modifier.width(timeline).height(GRID_ROW_HEIGHT)) {
                // The cell the remote lands on: what is on now, or the row's first.
                val landOn = cells.firstOrNull { it.startMillis <= now && now < it.endMillis } ?: cells.firstOrNull()
                cells.forEach { cell ->
                    val from = timeline * window.fraction(cell.startMillis)
                    val wide = timeline * window.fraction(cell.endMillis) - from
                    GridBox(
                        cell,
                        // Still fetching the row is not the same as the portal having nothing for it.
                        known = programmes != null,
                        now = now,
                        modifier = Modifier
                            .offset(x = from)
                            .width((wide - 3.dp).coerceAtLeast(6.dp))
                            .height(GRID_ROW_HEIGHT)
                            .then(if (landing != null && cell === landOn) Modifier.focusRequester(landing) else Modifier),
                        onClick = { cell.programme?.let { vm.activateProgramme(channel, it) } ?: vm.watch(channel) },
                        onLongClick = { vm.showChannelDay(channel) },
                    )
                }
            }
        }
    }
}

/** One box of the grid: a programme's name and times, or that nothing is listed. */
@Composable
private fun GridBox(cell: GridCell, known: Boolean, now: Long, modifier: Modifier, onClick: () -> Unit, onLongClick: () -> Unit) {
    val programme = cell.programme
    val live = programme != null && programme.startMillis <= now && now < programme.endMillis
    CobaltSurface(
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = modifier,
        shape = RoundedCornerShape(6.dp),
        container = if (live) Cobalt.Raised else Cobalt.Surface,
        border = if (live) Cobalt.Accent else Cobalt.Border,
        // A box that grew with focus would cover the ones beside it: the ring says enough.
        focusedScale = 1f,
    ) {
        // How far through it is, along the foot of the box: down the grid, the ends make the line at now.
        if (live && cell.endMillis > cell.startMillis) {
            val gone = ((now - cell.startMillis).toFloat() / (cell.endMillis - cell.startMillis)).coerceIn(0f, 1f)
            Box(Modifier.align(Alignment.BottomStart).fillMaxWidth(gone).height(3.dp).background(Cobalt.AccentBright))
        }
        Column(Modifier.padding(horizontal = 8.dp, vertical = 5.dp)) {
            Text(
                programme?.title ?: if (known) "No guide" else "…",
                fontSize = 14.sp,
                lineHeight = 17.sp,
                fontWeight = if (live) FontWeight.SemiBold else FontWeight.Normal,
                color = if (programme == null) Cobalt.Faint else Cobalt.Text,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
            if (programme != null) {
                Text(
                    time.range(programme),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    lineHeight = 13.sp,
                    color = if (live) Cobalt.AccentBright else Cobalt.Muted,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Clip,
                )
            }
        }
    }
}
