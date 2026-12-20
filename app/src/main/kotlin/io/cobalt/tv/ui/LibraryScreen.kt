package io.cobalt.tv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import io.cobalt.stalker.MediaItem
import io.cobalt.stalker.MediaKind
import io.cobalt.stalker.MediaSection
import io.cobalt.tv.AppViewModel
import io.cobalt.tv.Level
import io.cobalt.tv.LibraryUi
import io.cobalt.tv.Messages
import io.cobalt.tv.Screen
import io.cobalt.tv.TimeText
import io.cobalt.tv.ui.components.Brand
import io.cobalt.tv.ui.components.ButtonStyle
import io.cobalt.tv.ui.components.CobaltButton
import io.cobalt.tv.ui.components.CobaltSurface
import io.cobalt.tv.ui.components.CobaltTab
import io.cobalt.tv.ui.components.rememberNow
import io.cobalt.tv.ui.components.RemoteHint
import io.cobalt.tv.ui.theme.Cobalt
import io.cobalt.stalker.PortalError
import io.cobalt.tv.ui.theme.LocalLayout
import androidx.compose.runtime.snapshotFlow
import io.cobalt.tv.ui.theme.screenPadding

private val time = TimeText()

/**
 * One media section. The sections across the top; categories down the left;
 * the list in the middle, loading more as focus nears its end; and on the
 * right, the focused title's poster and details. OK plays a film or opens a
 * series; Back goes up a level, then back to live TV.
 */
@Composable
fun LibraryScreen(vm: AppViewModel, here: Screen.Library) {
    val browser = vm.library ?: return
    val ui by browser.ui.collectAsState()
    val state = ui ?: return
    var focused by remember(state.stack.size, state.categoryId) { mutableStateOf<MediaItem?>(null) }
    val firstItem = remember { FocusRequester() }
    val categoryFocus = remember { FocusRequester() }
    val listState = rememberLazyListState()
    val now = rememberNow()
    val layout = LocalLayout.current

    BackHandler { if (!browser.back()) vm.closeLibrary() }

    // A question over the screen (a download's preview) takes the remote's
    // focus; answered, it goes back to the title it was asked about.
    val asked = remember { FocusRequester() }
    val asking = vm.dialog != null
    var wasAsking by remember { mutableStateOf(false) }
    LaunchedEffect(asking) {
        if (!asking && wasAsking && !layout.touch) {
            withFrameNanos { }
            runCatching { asked.requestFocus() }
        }
        wasAsking = asking
    }

    // A new list (a section, a category, a level): start at its top, focused.
    val listKey = state.stack.size to state.top.query
    var focusedList by remember { mutableStateOf<Any?>(null) }
    LaunchedEffect(listKey, state.top.items.isNotEmpty()) {
        if (focusedList == listKey || state.top.items.isEmpty()) return@LaunchedEffect
        listState.scrollToItem(0)
        withFrameNanos { }
        if (state.stack.size > 1 || !state.section.hasCategories) {
            if (layout.touch || runCatching { firstItem.requestFocus() }.isSuccess) focusedList = listKey
        } else {
            focusedList = listKey
        }
    }
    LaunchedEffect(state.section, state.categories.isNotEmpty()) {
        if (!layout.touch && state.categories.isNotEmpty()) runCatching { categoryFocus.requestFocus() }
    }
    // Near the end of the list, the next page: as it scrolls into view, for a
    // finger, which moves no focus.
    LaunchedEffect(listState, listKey) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .collect { last -> if (last >= 0 && last >= (browser.ui.value?.top?.items?.size ?: 0) - 6) browser.loadMore() }
    }

    if (layout.compact) {
        CompactLibrary(vm, browser, state, listState, firstItem, now)
        return
    }

    Column(Modifier.fillMaxSize().background(Cobalt.Bg).padding(Cobalt.screenPadding)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Brand()
            // The sections scroll sideways when they do not all fit.
            LazyRow(
                Modifier.weight(1f).padding(start = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(4.dp),
            ) {
                item { CobaltTab("Live TV", selected = false, onClick = vm::closeLibrary) }
                items(MediaSection.entries) { section ->
                    CobaltTab(section.title, selected = section == state.section, onClick = { vm.openLibrary(section) })
                }
            }
            CobaltButton("Settings", onClick = vm::openSettings, style = ButtonStyle.Ghost)
            Text(time.clock(now), fontSize = 20.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace, maxLines = 1, softWrap = false)
        }
        Row(
            Modifier.padding(top = 10.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                state.path.joinToString("  ›  "),
                fontSize = 17.sp,
                color = Cobalt.Muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            SaveButtons(vm, state)
        }
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            if (state.section.hasCategories && state.stack.size == 1) {
                Categories(state, categoryFocus, onChoose = browser::selectCategory, Modifier.width(200.dp).fillMaxHeight())
            }
            Box(Modifier.weight(1f).fillMaxHeight()) {
                MediaList(
                    state = state,
                    listState = listState,
                    firstItem = firstItem,
                    onFocus = { index, item ->
                        focused = item
                        if (index >= state.top.items.size - 6) browser.loadMore()
                    },
                    returnTo = focused?.id,
                    returnFocus = asked,
                    onClick = vm::activateMedia,
                    onLongClick = vm::planDownload,
                    onRetry = browser::retry,
                )
            }
            Details(focused ?: state.top.items.firstOrNull(), Modifier.width(300.dp).fillMaxHeight())
        }
        RemoteHint(
            if (state.section.live) "OK  Play     ◀  Categories     Back  Up a level"
            else "OK  Play or open     Hold OK  Save to SAND     ◀  Categories     Back  Up a level",
        )
    }
}

/**
 * A section on a phone: one column. The sections, then the categories, as
 * chips to swipe through; then the list. Tap plays a film or opens a series;
 * Back goes up a level, then to live TV.
 */
@Composable
private fun CompactLibrary(
    vm: AppViewModel,
    browser: io.cobalt.tv.LibraryBrowser,
    state: LibraryUi,
    listState: androidx.compose.foundation.lazy.LazyListState,
    firstItem: FocusRequester,
    now: Long,
) {
    Column(Modifier.fillMaxSize().background(Cobalt.Bg).padding(Cobalt.screenPadding)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Brand(size = 24.dp, fontSize = 17)
            Spacer(Modifier.weight(1f))
            Text(time.clock(now), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace, maxLines = 1)
        }
        LazyRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(vertical = 4.dp)) {
            item { CobaltTab("Live TV", selected = false, onClick = vm::closeLibrary) }
            items(MediaSection.entries) { section ->
                CobaltTab(section.title, selected = section == state.section, onClick = { vm.openLibrary(section) })
            }
        }
        if (state.section.hasCategories && state.stack.size == 1 && state.categories.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(vertical = 4.dp)) {
                items(state.categories, key = { it.id }) { category ->
                    CobaltTab(category.title, selected = category.id == state.categoryId, onClick = { browser.selectCategory(category.id) })
                }
            }
        }
        Text(
            state.path.joinToString("  ›  "),
            fontSize = 15.sp,
            color = Cobalt.Muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )
        Row(Modifier.padding(top = 4.dp, bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SaveButtons(vm, state)
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            MediaList(
                state = state,
                listState = listState,
                firstItem = firstItem,
                onFocus = { _, _ -> },
                onClick = vm::activateMedia,
                onLongClick = vm::planDownload,
                onRetry = browser::retry,
            )
        }
    }
}

/** Saving the whole list on show, and the way to what is being saved. */
@Composable
private fun SaveButtons(vm: AppViewModel, state: LibraryUi) {
    if (!state.section.live && state.top.items.isNotEmpty()) {
        CobaltButton("↓ Download all", onClick = vm::planDownloadAll, compact = true)
    }
    CobaltButton("Downloads", onClick = vm::openTransfers, style = ButtonStyle.Ghost, compact = true)
}

@Composable
private fun Categories(state: LibraryUi, focus: FocusRequester, onChoose: (String) -> Unit, modifier: Modifier) {
    when {
        state.categoriesLoading -> Text("Fetching categories…", style = Cobalt.Small, modifier = modifier)
        state.categoriesError != null -> Text(Messages.portal(state.categoriesError).title, style = Cobalt.Small.copy(color = Cobalt.Warn), modifier = modifier)
        else -> LazyColumn(modifier, verticalArrangement = Arrangement.spacedBy(4.dp), contentPadding = PaddingValues(4.dp)) {
            items(state.categories, key = { it.id }) { category ->
                val selected = category.id == state.categoryId
                CobaltTab(
                    category.title,
                    selected = selected,
                    onClick = { onChoose(category.id) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(if (selected) Modifier.focusRequester(focus) else Modifier)
                        .onFocusChanged { if (it.isFocused && !selected) onChoose(category.id) },
                )
            }
        }
    }
}

@Composable
private fun MediaList(
    state: LibraryUi,
    listState: androidx.compose.foundation.lazy.LazyListState,
    firstItem: FocusRequester,
    onFocus: (Int, MediaItem) -> Unit,
    onClick: (MediaItem) -> Unit,
    onLongClick: (MediaItem) -> Unit,
    onRetry: () -> Unit,
    /** The title focus goes back to through [returnFocus], after a question over the list. */
    returnTo: String? = null,
    returnFocus: FocusRequester? = null,
) {
    val level = state.top
    if (level.items.isEmpty()) {
        EmptyList(state.section, level, onRetry)
        return
    }
    LazyColumn(
        state = listState,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        contentPadding = PaddingValues(6.dp),
    ) {
        itemsIndexed(level.items, key = { _, it -> it.id }) { index, item ->
            MediaRow(
                item,
                modifier = (if (index == 0) Modifier.focusRequester(firstItem) else Modifier)
                    .then(if (returnFocus != null && item.id == returnTo) Modifier.focusRequester(returnFocus) else Modifier)
                    .onFocusChanged { if (it.isFocused) onFocus(index, item) },
                onClick = { onClick(item) },
                // Radio is live: there is no file of it to save.
                onLongClick = if (item.section.live) null else ({ onLongClick(item) }),
            )
        }
        if (level.loading) item { Text("Loading more…", style = Cobalt.Small, modifier = Modifier.padding(12.dp)) }
        level.error?.let { error ->
            item {
                Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(Messages.portal(error).title, style = Cobalt.Small.copy(color = Cobalt.Warn), modifier = Modifier.padding(end = 12.dp))
                    CobaltButton("Try again", onClick = onRetry)
                }
            }
        }
    }
}

@Composable
private fun EmptyList(section: MediaSection, level: Level, onRetry: () -> Unit) {
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        when {
            level.error == PortalError.NotOffered -> {
                Text("No ${section.title.lowercase()} on this portal", style = Cobalt.H2)
                Text(
                    if (section == MediaSection.SERIES) {
                        "The portal sent nothing back for its series section. Many portals keep series in the " +
                            "Video club, in categories of their own."
                    } else {
                        "The portal sent nothing back for this section."
                    },
                    style = Cobalt.Lede,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 6.dp, bottom = 14.dp),
                )
                CobaltButton("Try again", onClick = onRetry, style = ButtonStyle.Ghost)
            }
            level.error != null -> {
                val m = Messages.portal(level.error)
                Text(m.title, style = Cobalt.H2)
                Text("This portal may not offer ${section.title.lowercase()}. ${m.body}", style = Cobalt.Lede, modifier = Modifier.padding(top = 6.dp, bottom = 14.dp))
                CobaltButton("Try again", onClick = onRetry, style = ButtonStyle.Primary)
            }
            level.loading || !level.done -> Text("Fetching ${level.title}…", style = Cobalt.H2)
            else -> Text("Nothing here", style = Cobalt.H2)
        }
    }
}

/** A poster, the title, and a line of what it is. */
@Composable
internal fun MediaRow(item: MediaItem, modifier: Modifier, onLongClick: (() -> Unit)? = null, onClick: () -> Unit) {
    CobaltSurface(onClick = onClick, onLongClick = onLongClick, modifier = modifier.fillMaxWidth(), container = Cobalt.Surface, focusedScale = 1.02f) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Poster(item, Modifier.size(40.dp, 60.dp))
            Column(Modifier.weight(1f)) {
                Text(item.title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val meta = meta(item)
                if (meta.isNotEmpty()) Text(meta, style = Cobalt.Small, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(
                when {
                    item.playable -> "▶"
                    else -> "›"
                },
                fontSize = 20.sp,
                color = Cobalt.AccentBright,
            )
        }
    }
}

/** The focused title, as a details page sets it out. */
@Composable
private fun Details(item: MediaItem?, modifier: Modifier) {
    Column(modifier) {
        if (item == null) return@Column
        if (item.poster != null) Poster(item, Modifier.fillMaxWidth(0.62f).aspectRatio(2f / 3f).padding(bottom = 12.dp))
        Text(item.title, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        val meta = meta(item)
        if (meta.isNotEmpty()) Text(meta, fontSize = 14.sp, color = Cobalt.AccentBright, modifier = Modifier.padding(top = 4.dp))
        item.genres?.let { Text(it, style = Cobalt.Small, modifier = Modifier.padding(top = 4.dp)) }
        item.description?.let {
            Text(it, style = Cobalt.Small.copy(lineHeight = 18.sp, color = Cobalt.Text), maxLines = 7, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 10.dp))
        }
        item.people?.let { Text(it, style = Cobalt.Small, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp)) }
    }
}

@Composable
private fun Poster(item: MediaItem, modifier: Modifier) {
    Box(modifier.clip(RoundedCornerShape(6.dp)).background(Color(0x14FFFFFF)), contentAlignment = Alignment.Center) {
        if (item.poster != null) {
            AsyncImage(model = item.poster, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Text(
                when (item.kind) {
                    MediaKind.SERIES, MediaKind.SEASON -> "▤"
                    MediaKind.FOLDER -> "♫"
                    else -> if (item.section == MediaSection.RADIO) "◉" else "▶"
                },
                fontSize = 18.sp,
                color = Cobalt.Faint,
            )
        }
    }
}

/** "2019 · 112 min · ★ 7.1", or what of it the portal gave; "Series" for one. */
private fun meta(item: MediaItem): String = listOfNotNull(
    when (item.kind) {
        MediaKind.SERIES -> if (item.episodes.isNotEmpty()) "${item.episodes.size} episodes" else "Series"
        MediaKind.SEASON -> "Season"
        else -> null
    },
    item.year,
    item.duration,
    item.rating?.let { "★ $it" },
).joinToString(" · ")
