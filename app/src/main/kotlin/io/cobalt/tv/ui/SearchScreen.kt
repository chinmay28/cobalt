package io.cobalt.tv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import io.cobalt.stalker.Channel
import io.cobalt.tv.AppViewModel
import io.cobalt.tv.Messages
import io.cobalt.tv.SearchModel
import io.cobalt.tv.ui.components.Brand
import io.cobalt.tv.ui.components.CobaltSurface
import io.cobalt.tv.ui.components.TvTextField
import io.cobalt.tv.ui.components.RemoteHint
import io.cobalt.tv.ui.theme.Cobalt
import io.cobalt.tv.ui.theme.LocalLayout
import io.cobalt.tv.ui.theme.screenPadding

/**
 * One box for everything: channels by name or number as soon as two letters
 * are in, films and series once the portal answers. OK on a channel watches
 * it, on a film plays it, on a series opens it.
 */
@Composable
fun SearchScreen(vm: AppViewModel, model: SearchModel) {
    val ui by model.ui.collectAsState()
    val favourites by vm.favouriteIds.collectAsState()
    val box = remember { FocusRequester() }
    BackHandler { vm.closeSearch() }
    val layout = LocalLayout.current
    LaunchedEffect(Unit) { if (!layout.touch) runCatching { box.requestFocus() } }

    Column(Modifier.fillMaxSize().background(Cobalt.Bg).padding(Cobalt.screenPadding)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            Brand()
            Text("Search", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(14.dp))
        TvTextField(
            "Channel, film or series",
            ui.text,
            model::search,
            placeholder = if (layout.touch) "Tap to type" else "OK to type",
            note = when {
                !ui.searched -> "Type at least ${SearchModel.MIN_LENGTH} letters"
                ui.loading -> "Asking the portal…"
                ui.empty -> "Nothing found for “${ui.query}”"
                ui.error != null -> Messages.portal(ui.error!!).title
                else -> null
            },
            modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth(),
            outerRequester = box,
        )
        Spacer(Modifier.height(16.dp))
        if (layout.compact) {
            // One column on a phone: each kind under its own heading.
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(4.dp)) {
                heading("Channels", ui.channels.size)
                items(ui.channels, key = { "c" + it.id }) { channel ->
                    FoundChannel(
                        channel,
                        favourite = channel.id in favourites,
                        onClick = { vm.watch(channel) },
                        onLongClick = { vm.toggleFavourite(channel) },
                    )
                }
                heading("Video club", ui.films.size)
                items(ui.films, key = { "f" + it.id }) { MediaRow(it, Modifier, onLongClick = { vm.planDownload(it) }, onClick = { vm.openFound(it) }) }
                heading("Series", ui.series.size)
                items(ui.series, key = { "s" + it.id }) { MediaRow(it, Modifier, onLongClick = { vm.planDownload(it) }, onClick = { vm.openFound(it) }) }
            }
            return@Column
        }
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            Results("Channels", ui.channels.size, Modifier.weight(1f)) {
                items(ui.channels, key = { "c" + it.id }) { channel ->
                    FoundChannel(
                        channel,
                        favourite = channel.id in favourites,
                        onClick = { vm.watch(channel) },
                        onLongClick = { vm.toggleFavourite(channel) },
                    )
                }
            }
            Results("Video club", ui.films.size, Modifier.weight(1f)) {
                items(ui.films, key = { "f" + it.id }) { MediaRow(it, Modifier, onLongClick = { vm.planDownload(it) }, onClick = { vm.openFound(it) }) }
            }
            Results("Series", ui.series.size, Modifier.weight(1f)) {
                items(ui.series, key = { "s" + it.id }) { MediaRow(it, Modifier, onLongClick = { vm.planDownload(it) }, onClick = { vm.openFound(it) }) }
            }
        }
        RemoteHint("OK  Type / open     Hold OK on a channel  Favourite     Back  Live TV")
    }
}

/** A kind's heading in the one column, when it found anything. */
private fun androidx.compose.foundation.lazy.LazyListScope.heading(title: String, count: Int) {
    if (count == 0) return
    item(key = "h$title") {
        Text("$title  $count", style = Cobalt.H2, modifier = Modifier.padding(start = 4.dp, top = 8.dp, bottom = 2.dp))
    }
}

@Composable
private fun Results(
    title: String,
    count: Int,
    modifier: Modifier,
    content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit,
) {
    Column(modifier.fillMaxHeight()) {
        Text(if (count > 0) "$title  $count" else title, style = Cobalt.H2, modifier = Modifier.padding(start = 4.dp, bottom = 6.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(4.dp), content = content)
    }
}

@Composable
private fun FoundChannel(channel: Channel, favourite: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    CobaltSurface(onClick = onClick, onLongClick = onLongClick, modifier = Modifier.fillMaxWidth(), container = Cobalt.Surface, focusedScale = 1.02f) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(channel.number.toString(), fontFamily = FontFamily.Monospace, fontSize = 15.sp, color = Cobalt.Muted, modifier = Modifier.width(44.dp))
            ChannelLogo(channel, Modifier.size(48.dp, 32.dp))
            Text(
                channel.name,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(start = 10.dp),
            )
            if (favourite) Text("★", color = Cobalt.Warn, fontSize = 16.sp)
        }
    }
}
