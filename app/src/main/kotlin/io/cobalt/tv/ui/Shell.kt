package io.cobalt.tv.ui

import androidx.compose.runtime.getValue
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import io.cobalt.player.PlaybackState
import io.cobalt.tv.ActiveSession
import io.cobalt.tv.AppViewModel
import io.cobalt.tv.TimeText
import io.cobalt.tv.ui.components.Brand
import io.cobalt.tv.ui.components.ButtonStyle
import io.cobalt.tv.ui.components.CobaltButton
import io.cobalt.tv.ui.components.CobaltSurface
import io.cobalt.tv.ui.components.CobaltTab
import io.cobalt.tv.ui.components.DevMark
import io.cobalt.tv.ui.components.Glyph
import io.cobalt.tv.ui.components.Icon
import io.cobalt.tv.ui.components.ProgressLine
import io.cobalt.tv.ui.components.RemoteHint
import io.cobalt.tv.ui.components.VideoSurface
import io.cobalt.tv.ui.components.rememberNow
import io.cobalt.tv.ui.theme.Cobalt
import io.cobalt.tv.ui.theme.LocalLayout
import io.cobalt.tv.ui.theme.screenPadding

private val time = TimeText()

/** The places the navigation bar leads to, the same on every screen that has one. */
enum class Destination(val label: String, val glyph: Glyph) {
    LIVE("Live TV", Glyph.TV),
    GUIDE("Guide", Glyph.GUIDE),
    LIBRARY("Library", Glyph.LIBRARY),
    SEARCH("Search", Glyph.SEARCH),
}

private fun AppViewModel.go(to: Destination) = when (to) {
    Destination.LIVE -> showLive()
    Destination.GUIDE -> openGuide()
    Destination.LIBRARY -> showLibrary()
    Destination.SEARCH -> openSearch()
}

/**
 * The frame around every screen of an open portal, so getting about is the
 * same from all of them.
 *
 * On a TV: the navigation bar across the top, [content] under it, and the
 * remote's keys for the screen ([hint]) along the bottom. On a phone: a
 * header, [content], the channel playing as a strip to tap for full screen,
 * and the navigation bar along the bottom, under the thumb.
 */
@Composable
fun AppShell(
    vm: AppViewModel,
    session: ActiveSession,
    here: Destination,
    hint: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    val now = rememberNow()
    if (LocalLayout.current.compact) {
        Column(Modifier.fillMaxSize().background(Cobalt.Bg)) {
            Column(Modifier.weight(1f).padding(start = 14.dp, end = 14.dp, top = 12.dp)) {
                CompactHeader(vm, session, now)
                content()
            }
            MiniPlayer(vm, session, now)
            BottomNav(vm, here)
        }
    } else {
        Column(Modifier.fillMaxSize().background(Cobalt.Bg).padding(Cobalt.screenPadding)) {
            TopNav(vm, here, now)
            Spacer(Modifier.height(12.dp))
            Column(Modifier.weight(1f).fillMaxWidth(), content = content)
            // Along the bottom: the remote's keys for this screen, and whose channels these are.
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.weight(1f)) { RemoteHint(hint) }
                Text(session.profile.name, style = Cobalt.Small, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 200.dp))
                if (session.cleartext) Tag("Unencrypted", warn = true)
            }
        }
    }
}

/** The TV's bar: where you are among the destinations, then what is being saved, Settings and the time. */
@Composable
private fun TopNav(vm: AppViewModel, here: Destination, now: Long) {
    val jobs by vm.transfers.collectAsState()
    val saving = jobs.count { it.active }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Brand()
        Spacer(Modifier.width(12.dp))
        Destination.entries.forEach { to ->
            CobaltTab(to.label, selected = to == here, onClick = { vm.go(to) })
        }
        Spacer(Modifier.weight(1f))
        // What is saved and saving, with a count while something is.
        CobaltSurface(onClick = vm::openTransfers, container = Color.Transparent) {
            Row(
                Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Downloads", fontSize = 16.sp, maxLines = 1, softWrap = false)
                if (saving > 0) Text("↓ $saving", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Cobalt.AccentBright)
            }
        }
        CobaltButton("Settings", onClick = vm::openSettings, style = ButtonStyle.Ghost, compact = true)
        Text(
            time.clock(now),
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(start = 6.dp),
        )
        // `.devmark-rule`: hung off the header on a hairline, as in SAND TV.
        Box(Modifier.padding(horizontal = 4.dp).width(1.dp).height(30.dp).background(Cobalt.Border))
        DevMark(size = 32.dp)
    }
}

/** A phone's header: the name, the portal, and the time, which the hidden status bar no longer shows. */
@Composable
private fun CompactHeader(vm: AppViewModel, session: ActiveSession, now: Long) {
    val jobs by vm.transfers.collectAsState()
    val saving = jobs.count { it.active }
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
        if (saving > 0) CobaltButton("↓ $saving", onClick = vm::openTransfers, compact = true)
        Text(time.clock(now), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace, maxLines = 1)
        DevMark(size = 26.dp)
    }
}

/** A phone's bar, along the bottom: the destinations, and Settings. */
@Composable
private fun BottomNav(vm: AppViewModel, here: Destination) {
    Column(Modifier.fillMaxWidth().background(Cobalt.Surface)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Cobalt.Border))
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 5.dp)) {
            Destination.entries.forEach { to ->
                NavItem(to.label, to.glyph, selected = to == here, onClick = { vm.go(to) }, Modifier.weight(1f))
            }
            NavItem("Settings", Glyph.SETTINGS, selected = false, onClick = vm::openSettings, Modifier.weight(1f))
        }
    }
}

@Composable
private fun NavItem(label: String, glyph: Glyph, selected: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val tint = if (selected) Cobalt.AccentBright else Cobalt.Muted
    CobaltSurface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        container = if (selected) Cobalt.Raised else Color.Transparent,
        border = Color.Transparent,
        focusedScale = 1f,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Icon(glyph, size = 22.dp, tint = tint)
            Text(
                label,
                fontSize = 11.sp,
                color = if (selected) Cobalt.Text else Cobalt.Muted,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/**
 * The channel playing, as a strip above a phone's navigation bar wherever
 * the bar is: tap it for full screen, or stop it. Live TV plays on under the
 * guide, the library and search, so this is what says what is on, and stops it.
 */
@Composable
private fun MiniPlayer(vm: AppViewModel, session: ActiveSession, now: Long) {
    val playback by vm.player.state.collectAsState()
    val channel = playback.channelOrNull() ?: return
    val guide = rememberGuide(session, channel.id)
    val current = guide?.firstOrNull { it.startMillis <= now && now < it.endMillis }
    val castingTo by vm.player.castingTo.collectAsState()
    Column(Modifier.fillMaxWidth().background(Cobalt.Raised)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Cobalt.Accent))
        Row(verticalAlignment = Alignment.CenterVertically) {
            CobaltSurface(
                onClick = { vm.watch(channel) },
                modifier = Modifier.weight(1f).semantics { contentDescription = "Now playing: full screen" },
                shape = RoundedCornerShape(0.dp),
                container = Color.Transparent,
                border = Color.Transparent,
                focusedScale = 1f,
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 14.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    MiniPicture(vm, playback)
                    Column(Modifier.weight(1f)) {
                        Text("${channel.number}  ${channel.name}", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            castingTo?.let { "Playing on $it" } ?: current?.title ?: "Tap for full screen",
                            fontSize = 13.sp,
                            color = if (current != null && castingTo == null) Cobalt.AccentBright else Cobalt.Muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (current != null) ProgressLine(current.progress(now), Modifier.fillMaxWidth().padding(top = 5.dp), height = 3.dp)
                    }
                }
            }
            CobaltSurface(
                onClick = vm::stopWatching,
                modifier = Modifier.padding(end = 10.dp).semantics { contentDescription = "Stop" },
                shape = RoundedCornerShape(22.dp),
                container = Color.Transparent,
                border = Cobalt.Border,
                focusedScale = 1f,
            ) {
                Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) { Icon(Glyph.STOP, size = 18.dp, tint = Cobalt.Text) }
            }
        }
    }
}

@Composable
private fun MiniPicture(vm: AppViewModel, playback: PlaybackState) {
    Box(
        Modifier.width(96.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(6.dp)).background(Color.Black),
        contentAlignment = Alignment.Center,
    ) {
        VideoSurface(vm.player.player, Modifier.fillMaxSize(), onStill = vm::keepStill)
        when (playback) {
            is PlaybackState.Opening -> Text("Tuning…", fontSize = 11.sp)
            is PlaybackState.Retrying -> Text("Reconnecting…", fontSize = 11.sp)
            is PlaybackState.Failed -> Text("Won't play", fontSize = 11.sp, color = Cobalt.Warn)
            else -> Unit
        }
    }
}

/** A line over a list: what it is, how much of it there is, and whatever goes at its right. */
@Composable
fun ListHeading(title: String, detail: String?, modifier: Modifier = Modifier, trailing: @Composable () -> Unit = {}) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        if (detail != null) Text(detail, style = Cobalt.Small, maxLines = 1, softWrap = false)
        Spacer(Modifier.weight(1f))
        trailing()
    }
}

/** "1 channel", "24 channels". */
fun channelCount(n: Int): String = if (n == 1) "1 channel" else "$n channels"
