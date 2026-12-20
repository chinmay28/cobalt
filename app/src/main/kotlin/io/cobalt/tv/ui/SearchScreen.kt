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
import io.cobalt.tv.ui.theme.Cobalt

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
    LaunchedEffect(Unit) { runCatching { box.requestFocus() } }

    Column(Modifier.fillMaxSize().background(Cobalt.Bg).padding(Cobalt.ScreenPadding)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            Brand()
            Text("Search", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(14.dp))
        TvTextField(
            "Channel, film or series",
            ui.text,
            model::search,
            placeholder = "OK to type",
            note = when {
                !ui.searched -> "Type at least ${SearchModel.MIN_LENGTH} letters"
                ui.loading -> "Asking the portal…"
                ui.empty -> "Nothing found for “${ui.query}”"
                ui.error != null -> Messages.portal(ui.error!!).title
                else -> null
            },
            modifier = Modifier.width(560.dp),
            outerRequester = box,
        )
        Spacer(Modifier.height(16.dp))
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
                items(ui.films, key = { "f" + it.id }) { MediaRow(it, Modifier, onClick = { vm.openFound(it) }) }
            }
            Results("Series", ui.series.size, Modifier.weight(1f)) {
                items(ui.series, key = { "s" + it.id }) { MediaRow(it, Modifier, onClick = { vm.openFound(it) }) }
            }
        }
        Text(
            "OK  Type / open     Hold OK on a channel  Favourite     Back  Live TV",
            style = Cobalt.Small.copy(color = Cobalt.Faint),
            modifier = Modifier.padding(top = 10.dp),
        )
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
