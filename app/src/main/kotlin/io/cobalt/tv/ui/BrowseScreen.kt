package io.cobalt.tv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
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
import io.cobalt.stalker.Genre
import io.cobalt.stalker.Programme
import io.cobalt.tv.ActiveSession
import io.cobalt.tv.AppViewModel
import io.cobalt.tv.CatalogStatus
import io.cobalt.tv.FavouritesBook
import io.cobalt.tv.Messages
import io.cobalt.tv.TimeText
import io.cobalt.tv.ui.components.Brand
import io.cobalt.tv.ui.components.ButtonStyle
import io.cobalt.tv.ui.components.Logo
import io.cobalt.tv.ui.components.ProgressLine
import io.cobalt.tv.ui.components.CobaltButton
import io.cobalt.tv.ui.components.CobaltSurface
import io.cobalt.tv.ui.components.CobaltTab
import io.cobalt.tv.ui.components.DevMark
import io.cobalt.tv.ui.components.VideoSurface
import io.cobalt.tv.ui.components.rememberNow
import io.cobalt.tv.ui.components.RemoteHint
import io.cobalt.tv.ui.theme.Cobalt
import io.cobalt.tv.ui.theme.LocalLayout
import io.cobalt.tv.ui.theme.screenPadding

private val time = TimeText()

/**
 * Genres down the left, the channels of the chosen one in the middle, and on
 * the right the channel playing, small, with the guide for whichever channel
 * has focus. OK on a channel watches it full screen; Back from there returns
 * here with the same channel focused and still playing.
 */
@Composable
fun BrowseScreen(vm: AppViewModel, session: ActiveSession) {
    val portalGenres by session.channels.genres.collectAsState(initial = emptyList())
    // "All", then the favourites the portal keeps, then the portal's own genres.
    val genres = remember(portalGenres) {
        if (portalGenres.isEmpty()) portalGenres
        else portalGenres.take(1) + Genre(FavouritesBook.GENRE_ID, "★ Favourites") + portalGenres.drop(1)
    }
    val favourites by vm.favouriteIds.collectAsState()
    val channels by vm.channelsInGenre.collectAsState()
    val playback by vm.player.state.collectAsState()
    val playing = playback.channelOrNull()
    var focused by remember { mutableStateOf<Channel?>(null) }
    val now = rememberNow()
    val listState = rememberLazyListState()
    val target = remember { FocusRequester() }
    val genreFocus = remember { FocusRequester() }
    // The channel to land on: the one playing, else the top of the list.
    val landOn = playing?.id?.takeIf { id -> channels.any { it.id == id } } ?: channels.firstOrNull()?.id
    var landed by remember { mutableStateOf(false) }
    val layout = LocalLayout.current

    BackHandler { vm.showProfiles() }

    LaunchedEffect(landOn, landed) {
        if (landed || landOn == null) return@LaunchedEffect
        val index = channels.indexOfFirst { it.id == landOn }
        if (index >= 0) listState.scrollToItem((index - 3).coerceAtLeast(0))
        // A finger needs no focus ring to start from.
        if (layout.touch) return@LaunchedEffect run { landed = true }
        withFrameNanos { }
        if (runCatching { target.requestFocus() }.isSuccess) landed = true
    }
    LaunchedEffect(genres.isNotEmpty(), channels.isEmpty()) {
        if (!layout.touch && channels.isEmpty() && genres.isNotEmpty()) runCatching { genreFocus.requestFocus() }
    }

    if (layout.compact) {
        CompactBrowse(vm, session, genres, channels, favourites, playback, now, listState)
        return
    }

    Column(Modifier.fillMaxSize().background(Cobalt.Bg).padding(Cobalt.screenPadding)) {
        TopBar(vm, session, genres.firstOrNull { it.id == vm.selectedGenreId }?.title ?: "All", now)
        Spacer(Modifier.height(16.dp))
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            // Genres: focus chooses, as tabs do.
            LazyColumn(
                Modifier.width(180.dp).fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                contentPadding = PaddingValues(4.dp),
            ) {
                items(genres, key = { it.id }) { genre ->
                    val selected = genre.id == vm.selectedGenreId
                    CobaltTab(
                        genre.title,
                        selected = selected,
                        // Focus chooses on a TV; a tap, on a touch screen.
                        onClick = { vm.selectGenre(genre.id); landed = false },
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(if (selected) Modifier.focusRequester(genreFocus) else Modifier)
                            .onFocusChanged { if (it.isFocused && !selected) vm.selectGenre(genre.id) },
                    )
                }
            }
            // Channels.
            Box(Modifier.weight(1f).fillMaxHeight()) {
                if (channels.isEmpty() && vm.selectedGenreId == FavouritesBook.GENRE_ID) {
                    NoFavourites()
                } else if (channels.isEmpty()) {
                    EmptyChannels(vm.catalogStatus)
                } else {
                    LazyColumn(
                        state = listState,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                    ) {
                        itemsIndexed(channels, key = { _, c -> c.id }) { _, channel ->
                            ChannelRow(
                                channel = channel,
                                session = session,
                                playing = channel.id == playing?.id,
                                favourite = channel.id in favourites,
                                now = now,
                                modifier = (if (channel.id == landOn) Modifier.focusRequester(target) else Modifier)
                                    .onFocusChanged { if (it.isFocused) focused = channel },
                                onClick = { vm.watch(channel) },
                                onLongClick = { vm.toggleFavourite(channel) },
                            )
                        }
                    }
                }
            }
            // Preview and guide.
            Preview(vm, session, playback, focused ?: playing, now, Modifier.width(300.dp).fillMaxHeight())
        }
        RemoteHint("OK  Watch     Hold OK  Favourite     0–9  Jump to a number     ◀  Genres     Back  Portals")
    }
}

/**
 * The channel list on a phone: one column. The actions along the top, the
 * channel playing as a strip to tap for full screen, the genres as chips to
 * swipe through, and the channels. Tap watches, a long press makes a favourite.
 */
@Composable
private fun CompactBrowse(
    vm: AppViewModel,
    session: ActiveSession,
    genres: List<Genre>,
    channels: List<Channel>,
    favourites: List<String>,
    playback: PlaybackState,
    now: Long,
    listState: androidx.compose.foundation.lazy.LazyListState,
) {
    val playing = playback.channelOrNull()
    Column(Modifier.fillMaxSize().background(Cobalt.Bg).padding(Cobalt.screenPadding)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Brand(size = 24.dp, fontSize = 17)
            Text(
                session.profile.name,
                fontSize = 13.sp,
                color = Cobalt.Muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (session.cleartext) Tag("Unencrypted", warn = true)
            Text(time.clock(now), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace, maxLines = 1)
            DevMark(size = 26.dp)
        }
        LazyRow(
            Modifier.padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(vertical = 4.dp),
        ) {
            item { CobaltButton("Guide", onClick = { vm.openGuide() }, compact = true) }
            item { CobaltButton("Search", onClick = vm::openSearch, compact = true) }
            item { CobaltButton("Video club", onClick = { vm.openLibrary(io.cobalt.stalker.MediaSection.VOD) }, compact = true) }
            item { CobaltButton("Settings", onClick = vm::openSettings, style = ButtonStyle.Ghost, compact = true) }
            // A swipe along: the four before it are all an upright phone has room for.
            item { CobaltButton("Downloads", onClick = vm::openTransfers, compact = true) }
        }
        if (playing != null) {
            NowPlaying(vm, session, playback, playing, now, Modifier.padding(top = 8.dp))
        }
        LazyRow(
            Modifier.padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = PaddingValues(vertical = 4.dp),
        ) {
            items(genres, key = { it.id }) { genre ->
                CobaltTab(genre.title, selected = genre.id == vm.selectedGenreId, onClick = { vm.selectGenre(genre.id) })
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth().padding(top = 6.dp)) {
            when {
                channels.isEmpty() && vm.selectedGenreId == FavouritesBook.GENRE_ID -> NoFavourites()
                channels.isEmpty() -> EmptyChannels(vm.catalogStatus)
                else -> LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(vertical = 4.dp)) {
                    items(channels, key = { it.id }) { channel ->
                        ChannelRow(
                            channel = channel,
                            session = session,
                            playing = channel.id == playing?.id,
                            favourite = channel.id in favourites,
                            now = now,
                            modifier = Modifier,
                            onClick = { vm.watch(channel) },
                            onLongClick = { vm.toggleFavourite(channel) },
                        )
                    }
                }
            }
        }
    }
}

/** The channel playing, small, with what is on: tap for full screen. */
@Composable
private fun NowPlaying(vm: AppViewModel, session: ActiveSession, playback: PlaybackState, channel: Channel, now: Long, modifier: Modifier) {
    val guide = rememberGuide(session, channel.id)
    val current = guide?.firstOrNull { it.startMillis <= now && now < it.endMillis }
    CobaltSurface(onClick = { vm.watch(channel) }, modifier = modifier.fillMaxWidth(), container = Cobalt.Raised, border = Cobalt.Accent, focusedScale = 1.02f) {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                Modifier.width(144.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(6.dp)).background(Color.Black),
                contentAlignment = Alignment.Center,
            ) {
                VideoSurface(vm.player.player, Modifier.fillMaxSize())
                when (playback) {
                    is PlaybackState.Opening -> Text("Tuning…", fontSize = 12.sp)
                    is PlaybackState.Retrying -> Text("Reconnecting…", fontSize = 12.sp)
                    is PlaybackState.Failed -> Text(Messages.playback(playback.reason).title, fontSize = 12.sp, color = Cobalt.Warn, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    else -> Unit
                }
            }
            Column(Modifier.weight(1f)) {
                Text("${channel.number}  ${channel.name}", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (current != null) {
                    Text(current.title, fontSize = 14.sp, color = Cobalt.AccentBright, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    ProgressLine(current.progress(now), Modifier.fillMaxWidth().padding(top = 6.dp), height = 3.dp)
                }
                val castingTo by vm.player.castingTo.collectAsState()
                Text(castingTo?.let { "Playing on $it" } ?: "Tap for full screen", style = Cobalt.Small, modifier = Modifier.padding(top = 4.dp))
            }
            CobaltButton("■", onClick = vm::stopWatching, style = ButtonStyle.Ghost, compact = true)
        }
    }
}

@Composable
private fun TopBar(vm: AppViewModel, session: ActiveSession, genre: String, now: Long) {
    val jobs by vm.transfers.collectAsState()
    val saving = jobs.count { it.active }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Brand()
        // The portal over the genre, so both fit beside the buttons.
        Column(Modifier.weight(1f).padding(start = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    session.profile.name,
                    fontSize = 13.sp,
                    color = Cobalt.Muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (session.cleartext) {
                    Spacer(Modifier.width(8.dp))
                    Tag("Unencrypted", warn = true)
                }
            }
            Text(genre, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        when (val status = vm.catalogStatus) {
            CatalogStatus.Updating -> Text("Updating…", style = Cobalt.Small, maxLines = 1)
            is CatalogStatus.Failed -> Text("Not updated", style = Cobalt.Small.copy(color = Cobalt.Warn), maxLines = 1)
            CatalogStatus.Idle -> Unit
        }
        CobaltButton("Guide", onClick = { vm.openGuide() }, compact = true)
        CobaltButton("Search", onClick = vm::openSearch, compact = true)
        CobaltButton("Video club", onClick = { vm.openLibrary(io.cobalt.stalker.MediaSection.VOD) }, compact = true)
        // Only while something is being saved, and short, so the portal's name keeps its room.
        // Downloads is always in the video club and in Settings.
        if (saving > 0) CobaltButton("↓ $saving", onClick = vm::openTransfers, compact = true)
        CobaltButton("Settings", onClick = vm::openSettings, style = ButtonStyle.Ghost, compact = true)
        Text(time.clock(now), fontSize = 20.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace, maxLines = 1, softWrap = false)
        // `.devmark-rule`: hung off the header on a hairline, as in SAND TV.
        Box(Modifier.width(1.dp).height(30.dp).background(Cobalt.Border))
        DevMark(size = 32.dp)
    }
}

@Composable
private fun NoFavourites() {
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Text("No favourites yet", style = Cobalt.H2)
        Text(
            "Hold OK on a channel to add it. Favourites are kept on the portal, so every box on the account has them.",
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
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                channel.number.toString(),
                fontFamily = FontFamily.Monospace,
                fontSize = 16.sp,
                color = if (playing) Cobalt.AccentBright else Cobalt.Muted,
                modifier = Modifier.width(42.dp),
            )
            ChannelLogo(channel, Modifier.size(52.dp, 34.dp))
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
            if (favourite) Text("★", fontSize = 16.sp, color = Cobalt.Warn)
            if (playing) Dot()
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
            if (playback.channelOrNull() != null) VideoSurface(vm.player.player, Modifier.fillMaxSize())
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
