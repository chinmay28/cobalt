package io.ipstb.tv.ui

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
import androidx.compose.foundation.lazy.LazyColumn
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
import io.ipstb.player.PlaybackState
import io.ipstb.stalker.Channel
import io.ipstb.stalker.Genre
import io.ipstb.stalker.Programme
import io.ipstb.tv.ActiveSession
import io.ipstb.tv.AppViewModel
import io.ipstb.tv.CatalogStatus
import io.ipstb.tv.Messages
import io.ipstb.tv.TimeText
import io.ipstb.tv.ui.components.Brand
import io.ipstb.tv.ui.components.ButtonStyle
import io.ipstb.tv.ui.components.Logo
import io.ipstb.tv.ui.components.ProgressLine
import io.ipstb.tv.ui.components.SandButton
import io.ipstb.tv.ui.components.SandSurface
import io.ipstb.tv.ui.components.SandTab
import io.ipstb.tv.ui.components.VideoSurface
import io.ipstb.tv.ui.components.rememberNow
import io.ipstb.tv.ui.theme.Sand

private val time = TimeText()

/**
 * Genres down the left, the channels of the chosen one in the middle, and on
 * the right the channel playing, small, with the guide for whichever channel
 * has focus. OK on a channel watches it full screen; Back from there returns
 * here with the same channel focused and still playing.
 */
@Composable
fun BrowseScreen(vm: AppViewModel, session: ActiveSession) {
    val genres by session.channels.genres.collectAsState(initial = emptyList())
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

    BackHandler { vm.showProfiles() }

    LaunchedEffect(landOn, landed) {
        if (landed || landOn == null) return@LaunchedEffect
        val index = channels.indexOfFirst { it.id == landOn }
        if (index >= 0) listState.scrollToItem((index - 3).coerceAtLeast(0))
        withFrameNanos { }
        if (runCatching { target.requestFocus() }.isSuccess) landed = true
    }
    LaunchedEffect(genres.isNotEmpty(), channels.isEmpty()) {
        if (channels.isEmpty() && genres.isNotEmpty()) runCatching { genreFocus.requestFocus() }
    }

    Column(Modifier.fillMaxSize().background(Sand.Bg).padding(Sand.ScreenPadding)) {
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
                    SandTab(
                        genre.title,
                        selected = selected,
                        onClick = { landed = false },
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(if (selected) Modifier.focusRequester(genreFocus) else Modifier)
                            .onFocusChanged { if (it.isFocused && !selected) vm.selectGenre(genre.id) },
                    )
                }
            }
            // Channels.
            Box(Modifier.weight(1f).fillMaxHeight()) {
                if (channels.isEmpty()) {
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
                                now = now,
                                modifier = (if (channel.id == landOn) Modifier.focusRequester(target) else Modifier)
                                    .onFocusChanged { if (it.isFocused) focused = channel },
                                onClick = { vm.watch(channel) },
                            )
                        }
                    }
                }
            }
            // Preview and guide.
            Preview(vm, session, playback, focused ?: playing, now, Modifier.width(300.dp).fillMaxHeight())
        }
        Text(
            "OK  Watch     0–9  Jump to a number     ◀  Genres     Back  Portals",
            style = Sand.Small.copy(color = Sand.Faint),
            modifier = Modifier.padding(top = 10.dp),
        )
    }
}

@Composable
private fun TopBar(vm: AppViewModel, session: ActiveSession, genre: String, now: Long) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
        Brand()
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Text(session.profile.name, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Text("  ›  $genre", fontSize = 17.sp, color = Sand.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (session.cleartext) {
                Spacer(Modifier.width(12.dp))
                Tag("Unencrypted", warn = true)
            }
        }
        when (val status = vm.catalogStatus) {
            CatalogStatus.Updating -> Text("Updating channels…", style = Sand.Small)
            is CatalogStatus.Failed -> Text("Channel list not updated", style = Sand.Small.copy(color = Sand.Warn))
            CatalogStatus.Idle -> Unit
        }
        SandButton("Settings", onClick = vm::openSettings, style = ButtonStyle.Ghost)
        Text(time.clock(now), fontSize = 20.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace)
    }
}

@Composable
private fun EmptyChannels(status: CatalogStatus) {
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        when (status) {
            CatalogStatus.Updating, CatalogStatus.Idle -> {
                Text("Fetching the channel list…", style = Sand.H2)
                Text("The first time can take a moment.", style = Sand.Lede, modifier = Modifier.padding(top = 6.dp))
            }
            is CatalogStatus.Failed -> {
                val m = Messages.portal(status.error)
                Text(m.title, style = Sand.H2)
                Text(m.body, style = Sand.Lede, modifier = Modifier.padding(top = 6.dp))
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
    now: Long,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val guide = rememberGuide(session, channel.id)
    val current = guide?.firstOrNull { it.startMillis <= now && now < it.endMillis }
    SandSurface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        container = if (playing) Sand.Raised else Sand.Surface,
        border = if (playing) Sand.Accent else Sand.Border,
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
                color = if (playing) Sand.AccentBright else Sand.Muted,
                modifier = Modifier.width(42.dp),
            )
            ChannelLogo(channel, Modifier.size(52.dp, 34.dp))
            Column(Modifier.weight(1f)) {
                Text(channel.name, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (current != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            current.title,
                            style = Sand.Small,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        ProgressLine(current.progress(now), Modifier.width(60.dp).padding(start = 8.dp), height = 3.dp)
                    }
                }
            }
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
            Text(channel.name.take(2).uppercase(), fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Sand.Faint)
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
                .border(1.dp, Sand.Border, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center,
        ) {
            if (playback.channelOrNull() != null) VideoSurface(vm.player.player, Modifier.fillMaxSize())
            when (playback) {
                PlaybackState.Idle -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Logo(44.dp)
                    Text("Choose a channel", style = Sand.Small, modifier = Modifier.padding(top = 8.dp))
                }
                is PlaybackState.Opening -> StatusChip("Tuning…")
                is PlaybackState.Retrying -> StatusChip("Reconnecting (${playback.retry} of ${playback.of})…")
                is PlaybackState.Failed -> StatusChip(Messages.playback(playback.reason).title, warn = true)
                is PlaybackState.Playing -> Unit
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
        color = if (warn) Sand.Warn else Sand.Text,
        modifier = Modifier.clip(RoundedCornerShape(14.dp)).background(Sand.Panel).padding(horizontal = 12.dp, vertical = 5.dp),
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
            guide == null -> Text("Fetching the guide…", style = Sand.Small, modifier = Modifier.padding(top = 6.dp))
            current == null && next == null -> Text("No guide for this channel", style = Sand.Small, modifier = Modifier.padding(top = 6.dp))
        }
        if (current != null) {
            Text(current.title, fontSize = 16.sp, color = Sand.AccentBright, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
            Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(time.range(current), style = Sand.Small, modifier = Modifier.padding(end = 10.dp))
                Text(time.remaining(current, now), style = Sand.Small)
            }
            ProgressLine(current.progress(now), Modifier.fillMaxWidth().padding(top = 6.dp))
            current.description?.let {
                Text(it, style = Sand.Small.copy(lineHeight = 18.sp), maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
            }
        }
        if (next != null) {
            Text("Next  ${time.clock(next.startMillis)}", style = Sand.Small, modifier = Modifier.padding(top = 12.dp))
            Text(next.title, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/**
 * Now and next for [channelId], null until the guide answers. Asking is cheap:
 * [io.ipstb.catalog.EpgRepository] caches, shares and paces the requests.
 */
@Composable
fun rememberGuide(session: ActiveSession, channelId: String): List<Programme>? {
    var guide by remember(channelId) { mutableStateOf<List<Programme>?>(null) }
    LaunchedEffect(session, channelId) {
        guide = session.epg.peek(channelId) ?: session.epg.nowNext(channelId)
    }
    return guide
}

fun PlaybackState.channelOrNull(): Channel? = when (this) {
    PlaybackState.Idle -> null
    is PlaybackState.Opening -> channel
    is PlaybackState.Playing -> channel
    is PlaybackState.Retrying -> channel
    is PlaybackState.Failed -> channel
}
