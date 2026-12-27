package io.cobalt.tv.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import io.cobalt.player.PlaybackState
import io.cobalt.player.item
import io.cobalt.stalker.Channel
import io.cobalt.stalker.Programme
import io.cobalt.tv.ActiveSession
import io.cobalt.tv.AppViewModel
import io.cobalt.tv.CatalogStatus
import io.cobalt.tv.CategoryList
import io.cobalt.tv.FavouritesBook
import io.cobalt.tv.Messages
import io.cobalt.tv.TimeText
import io.cobalt.tv.browse.BrowseLevel
import io.cobalt.tv.browse.channelTiles
import io.cobalt.tv.ui.components.Glyph
import io.cobalt.tv.ui.components.Logo
import io.cobalt.tv.ui.components.ProgressLine
import io.cobalt.tv.ui.components.CobaltSurface
import io.cobalt.tv.ui.components.VideoSurface
import io.cobalt.tv.ui.components.rememberNow
import io.cobalt.tv.ui.theme.Cobalt
import io.cobalt.tv.ui.theme.LocalLayout
import kotlinx.coroutines.launch

private val time = TimeText()

/**
 * Live TV. On a TV: the categories down the left (All, the favourites, the
 * channels watched last, the pinned genres, then the rest), the channels of
 * the chosen one in the middle, and on the right the channel playing, small,
 * with the guide for whichever channel has focus. OK on a channel watches it
 * full screen; Back from there returns here with the same channel focused and
 * still playing.
 *
 * On a phone: a wall of tiles, one to a category; a tap opens its channels, as
 * tiles or as a list, with the way back to the wall above them. The channel
 * playing is the strip above the navigation bar.
 */
@Composable
fun BrowseScreen(vm: AppViewModel, session: ActiveSession) {
    val shelf by vm.liveShelf.collectAsState()
    val favourites by vm.favouriteIds.collectAsState()
    val channels by vm.channelsInGenre.collectAsState()
    val stills by vm.stills.collectAsState()
    val covers by vm.liveCovers.collectAsState()
    val playback by vm.player.state.collectAsState()
    val playing = playback.channelOrNull()
    var focused by remember { mutableStateOf<Channel?>(null) }
    val now = rememberNow()
    val layout = LocalLayout.current
    val listState = rememberLazyListState()
    val gridState = rememberLazyGridState()
    // How many times a category has been opened from a phone's wall: each time, its channels from the top.
    var opened by remember { mutableIntStateOf(0) }
    val channelLanding = remember { Landing() }
    val railLanding = remember { Landing() }
    val scope = rememberCoroutineScope()
    val inList = remember(channels) { channels.mapTo(HashSet()) { it.id } }
    // The channel to land on: the one the remote was on last, else the one
    // playing, else the top of the list.
    val landOn = focused?.id?.takeIf { it in inList } ?: playing?.id?.takeIf { it in inList } ?: channels.firstOrNull()?.id
    var landed by remember { mutableStateOf(false) }
    val selected = shelf.find(vm.selectedGenreId)
    val live = CategoryList.Live

    // A phone's channels as tiles, unless a list was asked for.
    val tiles = channelTiles(vm.channelTiles, layout.compact)
    val onWall = layout.compact && vm.liveLevel == BrowseLevel.WALL

    // On a phone, Back from a category's channels is the wall of categories.
    BackHandler { if (layout.compact && !onWall) vm.showLiveLevel(BrowseLevel.WALL) else vm.showProfiles() }

    LaunchedEffect(landOn != null, landed) {
        if (landed || landOn == null) return@LaunchedEffect
        val index = channels.indexOfFirst { it.id == landOn }
        // Only the one on show can be scrolled: the other is not laid out.
        when {
            index < 0 || onWall -> Unit
            tiles -> gridState.scrollToItem((index - 2).coerceAtLeast(0))
            else -> listState.scrollToItem((index - 3).coerceAtLeast(0))
        }
        // A finger needs no focus ring to start from.
        if (layout.touch) return@LaunchedEffect run { landed = true }
        withFrameNanos { }
        if (runCatching { channelLanding.requester.requestFocus() }.isSuccess) landed = true
    }
    // A category opened from the wall: its channels from the top. They arrive a moment after the
    // grid does, which would otherwise hold its place on a channel of the category before.
    LaunchedEffect(opened, channels) {
        if (opened == 0 || onWall) return@LaunchedEffect
        withFrameNanos { }
        if (tiles) gridState.scrollToItem(0) else listState.scrollToItem(0)
    }
    // The categories put away (≡ Menu, or Done): the remote goes back to the channels.
    val setting = vm.categorySheet != null
    var wasSetting by remember { mutableStateOf(false) }
    LaunchedEffect(setting) {
        if (!setting && wasSetting) landed = false
        wasSetting = setting
    }
    LaunchedEffect(!shelf.isEmpty, channels.isEmpty()) {
        if (!layout.touch && channels.isEmpty() && !shelf.isEmpty) runCatching { railLanding.requester.requestFocus() }
    }

    // Another category: its channels from the top.
    val choose: (String) -> Unit = { id ->
        if (id != vm.selectedGenreId) {
            vm.selectGenre(id)
            scope.launch { listState.scrollToItem(0) }
        }
    }
    val list: @Composable () -> Unit = {
        when {
            channels.isEmpty() && vm.selectedGenreId == FavouritesBook.GENRE_ID -> NoFavourites()
            channels.isEmpty() -> EmptyChannels(vm.catalogStatus)
            tiles -> LazyVerticalGrid(
                columns = GridCells.Adaptive(TileWidth),
                state = gridState,
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(vertical = 6.dp),
            ) {
                gridItems(channels, key = { it.id }) { channel ->
                    ChannelTile(
                        channel = channel,
                        session = session,
                        playing = channel.id == playing?.id,
                        favourite = channel.id in favourites,
                        now = now,
                        modifier = Modifier.onFocusChanged { if (it.isFocused) focused = channel },
                        onClick = { vm.watch(channel) },
                        onFavourite = { vm.toggleFavourite(channel) },
                        still = stills[channel.id],
                    )
                }
            }
            else -> LazyColumn(
                Modifier.landsOn(channelLanding),
                state = listState,
                verticalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(horizontal = if (layout.compact) 0.dp else 6.dp, vertical = 6.dp),
            ) {
                items(channels, key = { it.id }) { channel ->
                    val lands = channel.id == landOn
                    if (lands) channelLanding.Mark()
                    ChannelRow(
                        channel = channel,
                        session = session,
                        playing = channel.id == playing?.id,
                        favourite = channel.id in favourites,
                        now = now,
                        modifier = (if (lands) Modifier.focusRequester(channelLanding.requester) else Modifier)
                            .onFocusChanged { if (it.isFocused) focused = channel },
                        onClick = { vm.watch(channel) },
                        onLongClick = { vm.toggleFavourite(channel) },
                    )
                }
            }
        }
    }

    AppShell(
        vm, session, Destination.LIVE,
        hint = "OK  Watch     Hold OK  Favourite     0–9  Channel number     ≡  Categories     Back  Portals",
    ) {
        if (layout.compact) {
            if (onWall) {
                CategoryWall(
                    "Live TV",
                    shelf,
                    vm.selectedGenreId,
                    onChoose = { vm.openGenre(it); opened++ },
                    onPin = { vm.togglePinned(live, it.id, it.title) },
                    onEdit = { vm.editCategories(live) },
                    modifier = Modifier.weight(1f),
                    waiting = if (vm.catalogStatus is CatalogStatus.Failed) null else "Fetching the channel list…",
                    stills = covers,
                )
                return@AppShell
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                BackToCategories(selected?.title ?: "All", onClick = { vm.showLiveLevel(BrowseLevel.WALL) }, modifier = Modifier.weight(1f, fill = false))
                Text(channelCount(channels.size), style = Cobalt.Small, maxLines = 1, softWrap = false)
                CatalogNote(vm.catalogStatus)
                Spacer(Modifier.weight(1f))
                // The button shows the other way of looking at them.
                GlyphButton(if (tiles) Glyph.LIST else Glyph.GRID, if (tiles) "Show as a list" else "Show as tiles") { vm.showChannelTiles(!tiles) }
            }
            Box(Modifier.weight(1f).fillMaxWidth().padding(top = 4.dp)) { list() }
            return@AppShell
        }
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            CategoryRail(
                shelf,
                vm.selectedGenreId,
                railLanding,
                onChoose = choose,
                onPin = { vm.togglePinned(live, it.id, it.title) },
                onEdit = { vm.editCategories(live) },
                modifier = Modifier.width(184.dp).fillMaxHeight(),
                // OK on a category goes on to its channels.
                onOk = { choose(it); landed = false },
            )
            Column(Modifier.weight(1f).fillMaxHeight()) {
                ListHeading(selected?.title ?: "All", channelCount(channels.size), Modifier.padding(horizontal = 6.dp)) {
                    CatalogNote(vm.catalogStatus)
                }
                Box(Modifier.weight(1f).fillMaxWidth().padding(top = 4.dp)) { list() }
            }
            // Preview and guide.
            // The picture is a glance at what is on; the room goes to the channels' names.
            Preview(vm, session, playback, focused ?: playing, now, Modifier.width(256.dp).fillMaxHeight())
        }
    }
}

/** Whether the channel list is being fetched again, or could not be. */
@Composable
private fun CatalogNote(status: CatalogStatus) {
    when (status) {
        CatalogStatus.Updating -> Text("Updating…", style = Cobalt.Small, maxLines = 1)
        is CatalogStatus.Failed -> Text("Not updated", style = Cobalt.Small.copy(color = Cobalt.Warn), maxLines = 1)
        CatalogStatus.Idle -> Unit
    }
}

@Composable
private fun NoFavourites() {
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Text("No favourites yet", style = Cobalt.H2)
        Text(
            (if (LocalLayout.current.touch) "Tap a channel's star to add it." else "Hold OK on a channel to add it.") +
                " Favourites are kept on the portal, so every box on the account has them.",
            style = Cobalt.Lede,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            modifier = Modifier.widthIn(max = 460.dp).padding(top = 6.dp),
        )
    }
}

@Composable
private fun EmptyChannels(status: CatalogStatus) {
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        when (status) {
            CatalogStatus.Updating, CatalogStatus.Idle -> {
                Text("Fetching the channel list…", style = Cobalt.H2)
                Text("The first time can take a moment.", style = Cobalt.Lede, modifier = Modifier.padding(top = 6.dp))
            }
            is CatalogStatus.Failed -> {
                val m = Messages.portal(status.error)
                Text(m.title, style = Cobalt.H2)
                Text(m.body, style = Cobalt.Lede, modifier = Modifier.padding(top = 6.dp))
            }
        }
    }
}

/** One channel: number, logo, name, and what is on now. */
@Composable
private fun ChannelRow(
    channel: Channel,
    session: ActiveSession,
    playing: Boolean,
    favourite: Boolean,
    now: Long,
    modifier: Modifier,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val guide = rememberGuide(session, channel.id)
    val current = guide?.firstOrNull { it.startMillis <= now && now < it.endMillis }
    CobaltSurface(
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = modifier.fillMaxWidth(),
        container = if (playing) Cobalt.Raised else Cobalt.Surface,
        border = if (playing) Cobalt.Accent else Cobalt.Border,
        focusedScale = 1.02f,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                channel.number.toString(),
                fontFamily = FontFamily.Monospace,
                fontSize = 16.sp,
                color = if (playing) Cobalt.AccentBright else Cobalt.Muted,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.width(40.dp),
            )
            ChannelLogo(channel, Modifier.size(48.dp, 32.dp))
            Column(Modifier.weight(1f)) {
                Text(channel.name, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (current != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            current.title,
                            style = Cobalt.Small,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        ProgressLine(current.progress(now), Modifier.width(60.dp).padding(start = 8.dp), height = 3.dp)
                    }
                }
            }
            if (channel.catchupDays > 0) Text("⟲", fontSize = 15.sp, color = Cobalt.Muted)
            if (playing) Dot()
            if (LocalLayout.current.touch) {
                // A finger has no Hold OK to find: the star is the button.
                Text(
                    "★",
                    fontSize = 20.sp,
                    color = if (favourite) Cobalt.Warn else Cobalt.Border,
                    modifier = Modifier
                        .semantics { contentDescription = if (favourite) "Take ${channel.name} out of favourites" else "Add ${channel.name} to favourites" }
                        .clickable(onClick = onLongClick)
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                )
            } else if (favourite) {
                Text("★", fontSize = 16.sp, color = Cobalt.Warn)
            }
        }
    }
}

@Composable
fun ChannelLogo(channel: Channel, modifier: Modifier) {
    Box(modifier.clip(RoundedCornerShape(6.dp)).background(Color(0x14FFFFFF)), contentAlignment = Alignment.Center) {
        if (channel.logo != null) {
            AsyncImage(model = channel.logo, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(3.dp))
        } else {
            Text(channel.name.take(2).uppercase(), fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Cobalt.Faint)
        }
    }
}

/** The small picture, its state, and the guide for the focused channel. */
@Composable
private fun Preview(
    vm: AppViewModel,
    session: ActiveSession,
    playback: PlaybackState,
    shown: Channel?,
    now: Long,
    modifier: Modifier,
) {
    Column(modifier) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(10.dp))
                .background(Color.Black)
                .border(1.dp, Cobalt.Border, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center,
        ) {
            if (playback.channelOrNull() != null) VideoSurface(vm.player.player, Modifier.fillMaxSize(), onStill = vm::keepStill)
            when (playback) {
                PlaybackState.Idle -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Logo(44.dp)
                    Text("Choose a channel", style = Cobalt.Small, modifier = Modifier.padding(top = 8.dp))
                }
                is PlaybackState.Opening -> StatusChip("Tuning…")
                is PlaybackState.Retrying -> StatusChip("Reconnecting (${playback.retry} of ${playback.of})…")
                is PlaybackState.Failed -> StatusChip(Messages.playback(playback.reason).title, warn = true)
                is PlaybackState.Playing, is PlaybackState.Ended -> Unit
            }
        }
        Spacer(Modifier.height(14.dp))
        if (shown != null) Guide(session, shown, now)
    }
}

@Composable
private fun StatusChip(text: String, warn: Boolean = false) {
    Text(
        text,
        fontSize = 14.sp,
        color = if (warn) Cobalt.Warn else Cobalt.Text,
        modifier = Modifier.clip(RoundedCornerShape(14.dp)).background(Cobalt.Panel).padding(horizontal = 12.dp, vertical = 5.dp),
    )
}

/** Now and next, the way SAND TV's details page sets out a film. */
@Composable
private fun Guide(session: ActiveSession, channel: Channel, now: Long) {
    val guide = rememberGuide(session, channel.id)
    val current = guide?.firstOrNull { it.startMillis <= now && now < it.endMillis }
    val next = guide?.firstOrNull { it.startMillis >= (current?.endMillis ?: now) }
    Column {
        Text(
            "${channel.number}  ${channel.name}",
            fontSize = 19.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        when {
            guide == null -> Text("Fetching the guide…", style = Cobalt.Small, modifier = Modifier.padding(top = 6.dp))
            current == null && next == null -> Text("No guide for this channel", style = Cobalt.Small, modifier = Modifier.padding(top = 6.dp))
        }
        if (current != null) {
            Text(current.title, fontSize = 16.sp, color = Cobalt.AccentBright, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
            Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(time.range(current), style = Cobalt.Small, modifier = Modifier.padding(end = 10.dp))
                Text(time.remaining(current, now), style = Cobalt.Small)
            }
            ProgressLine(current.progress(now), Modifier.fillMaxWidth().padding(top = 6.dp))
            current.description?.let {
                Text(it, style = Cobalt.Small.copy(lineHeight = 18.sp), maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
            }
        }
        if (next != null) {
            Text("Next  ${time.clock(next.startMillis)}", style = Cobalt.Small, modifier = Modifier.padding(top = 12.dp))
            Text(next.title, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/**
 * Now and next for [channelId], null until the guide answers. Asking is cheap:
 * [io.cobalt.catalog.EpgRepository] caches, shares and paces the requests.
 */
@Composable
fun rememberGuide(session: ActiveSession, channelId: String): List<Programme>? {
    var guide by remember(channelId) { mutableStateOf<List<Programme>?>(null) }
    LaunchedEffect(session, channelId) {
        guide = session.epg.peek(channelId) ?: session.epg.nowNext(channelId)
    }
    return guide
}

/** The channel playing or being tuned; null when idle or when something else plays. */
fun PlaybackState.channelOrNull(): Channel? = takeUnless { it is PlaybackState.Ended }?.item as? Channel
