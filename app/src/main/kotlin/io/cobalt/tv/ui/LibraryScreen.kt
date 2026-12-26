package io.cobalt.tv.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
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
import io.cobalt.tv.CategoryList
import io.cobalt.tv.browse.BrowseLevel
import io.cobalt.tv.browse.CategoryEntry
import io.cobalt.tv.browse.Resume
import io.cobalt.tv.browse.ResumeBook
import io.cobalt.tv.ui.components.ProgressLine
import io.cobalt.tv.Level
import io.cobalt.tv.LibraryUi
import io.cobalt.tv.Messages
import io.cobalt.tv.Screen
import io.cobalt.tv.formatPosition
import io.cobalt.tv.ui.components.ButtonStyle
import io.cobalt.tv.ui.components.CobaltButton
import io.cobalt.tv.ui.components.CobaltSurface
import io.cobalt.tv.ui.components.CobaltTab
import io.cobalt.tv.ui.components.Glyph
import io.cobalt.tv.ui.components.Icon
import io.cobalt.tv.ui.components.Overlay
import io.cobalt.tv.ui.components.TvTextField
import io.cobalt.tv.ui.theme.Cobalt
import io.cobalt.stalker.PortalError
import io.cobalt.tv.ui.theme.LocalLayout
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics

/**
 * The library: one media section at a time. The sections across the top;
 * categories down the left, what was left part-way first, then the pinned
 * ones; the titles in the middle, loading more as focus nears their end; and
 * on the right, the focused title's details. On a TV the titles are a wall
 * of posters where the portal sends posters, or a list, as chosen. OK plays a
 * film or opens a series; Back goes up a level, then back to live TV.
 *
 * On a phone: the sections, then a wall of tiles, one to a category; a tap
 * opens its titles, as posters or a list, with the way back to the wall.
 */
@Composable
fun LibraryScreen(vm: AppViewModel, here: Screen.Library) {
    val session = vm.session ?: return
    val browser = vm.library ?: return
    val ui by browser.ui.collectAsState()
    val state = ui ?: return
    val categories = CategoryList.Media(state.section)
    val prefs by vm.categoryPrefs(categories).collectAsState()
    // What was left part-way: a category of its own, and a mark on a title wherever it is listed.
    val resume by vm.resume.collectAsState()
    val leftAt = remember(resume) { resume.associateBy { it.item.id } }
    val partWay = remember(resume, state.section) { resume.count { it.item.section == state.section } }
    val shelf = remember(state.categories, prefs, partWay) { mediaShelf(state, prefs, partWay) }
    val continuing = state.categoryId == ResumeBook.CATEGORY_ID && state.stack.size == 1
    val rail = remember { Landing() }
    // OK on a category: on to its titles.
    var intoList by remember { mutableIntStateOf(0) }
    // Asking what to look for in this section, over the screen.
    var finding by remember { mutableStateOf(false) }
    var focused by remember(state.stack.size, state.categoryId) { mutableStateOf<MediaItem?>(null) }
    val firstItem = remember { FocusRequester() }
    val listState = rememberLazyListState()
    val gridState = rememberLazyGridState()
    val layout = LocalLayout.current
    // A wall of posters, where at least half of what is listed has one; unless a list was asked for.
    val posters = state.top.items.count { it.poster != null }
    val canWall = !continuing && posters > 0 && posters * 2 >= state.top.items.size
    val wall = canWall && vm.posterWall != false
    // A phone has the categories of a section as a wall of tiles, and a category's titles a tap in.
    val tiled = layout.compact && state.section.hasCategories && state.stack.size == 1 && !state.top.found
    val picking = tiled && vm.mediaLevel == BrowseLevel.WALL

    BackHandler {
        when {
            browser.back() -> Unit
            tiled && !picking -> vm.showMediaWall()
            else -> vm.closeLibrary()
        }
    }

    // A question over the screen (a download's preview) takes the remote's
    // focus; answered, it goes back to the title it was asked about.
    val asked = remember { FocusRequester() }
    val asking = vm.dialog != null || vm.categorySheet != null
    var wasAsking by remember { mutableStateOf(false) }
    LaunchedEffect(asking) {
        if (!asking && wasAsking && !layout.touch) {
            withFrameNanos { }
            // Asked from the categories rather than from a title: back to the one chosen.
            if (runCatching { asked.requestFocus() }.isFailure) runCatching { rail.requester.requestFocus() }
        }
        wasAsking = asking
    }

    // A new list (a section, a category, a level): start at its top, focused.
    val listKey = state.stack.size to state.top.query
    var focusedList by remember { mutableStateOf<Any?>(null) }
    LaunchedEffect(listKey, state.top.items.isNotEmpty()) {
        if (focusedList == listKey || state.top.items.isEmpty()) return@LaunchedEffect
        listState.scrollToItem(0)
        gridState.scrollToItem(0)
        withFrameNanos { }
        if (state.stack.size > 1 || !state.section.hasCategories) {
            if (layout.touch || runCatching { firstItem.requestFocus() }.isSuccess) focusedList = listKey
        } else {
            focusedList = listKey
        }
    }
    LaunchedEffect(state.section, state.categories.isNotEmpty()) {
        if (!layout.touch && state.categories.isNotEmpty()) runCatching { rail.requester.requestFocus() }
    }
    LaunchedEffect(intoList) {
        if (intoList == 0 || layout.touch) return@LaunchedEffect
        withFrameNanos { }
        runCatching { firstItem.requestFocus() }
    }
    // Near the end of the list, the next page: as it scrolls into view, for a
    // finger, which moves no focus.
    LaunchedEffect(listState, gridState, listKey, wall) {
        snapshotFlow {
            (if (wall) gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index else listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index) ?: -1
        }.collect { last -> if (last >= 0 && last >= (browser.ui.value?.top?.items?.size ?: 0) - 6) browser.loadMore() }
    }
    // Among what was left part-way, a row says what its title belongs to as well: the series and season.
    val overOf: (MediaItem) -> String? = { item -> if (continuing) leftAt[item.id]?.under?.takeIf { it.isNotEmpty() } else null }

    val onPin: (CategoryEntry) -> Unit = { vm.togglePinned(categories, it.id, it.title) }
    val sections: @Composable (Modifier) -> Unit = { modifier ->
        // The sections scroll sideways when they do not all fit.
        LazyRow(modifier, horizontalArrangement = Arrangement.spacedBy(if (layout.compact) 6.dp else 8.dp), contentPadding = PaddingValues(4.dp)) {
            items(MediaSection.entries) { section ->
                CobaltTab(section.title, selected = section == state.section, onClick = { vm.openLibrary(section) })
            }
        }
    }
    val path: @Composable (Modifier) -> Unit = { modifier ->
        Text(
            state.path.joinToString("  ›  "),
            fontSize = if (layout.compact) 15.sp else 17.sp,
            color = Cobalt.Muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = modifier,
        )
    }

    AppShell(
        vm, session, Destination.LIBRARY,
        hint = listOfNotNull(
            if (state.section.live) "OK  Play" else "OK  Play or open",
            "Hold OK  Save to SAND".takeUnless { state.section.live },
            "≡  Categories".takeIf { state.section.hasCategories },
            if (state.stack.size > 1) "Back  Up a level" else "Back  Live TV",
        ).joinToString("     "),
    ) {
        // A phone: one column. The sections, then the categories, as chips
        // to swipe through; then the list.
        if (layout.compact) {
            sections(Modifier.padding(top = 6.dp))
            if (picking) {
                CategoryWall(
                    state.section.title,
                    shelf,
                    selectedId = null,
                    onChoose = vm::selectMediaCategory,
                    onPin = onPin,
                    onEdit = { vm.editCategories(categories) },
                    modifier = Modifier.weight(1f),
                    waiting = state.categoriesError?.let { Messages.portal(it).title } ?: "Fetching categories…",
                )
                return@AppShell
            }
            // Where this list is: the category, with the way back to the wall; or the path down from it.
            if (tiled) {
                BackToCategories(shelf.find(state.categoryId)?.title ?: state.top.title, onClick = vm::showMediaWall, modifier = Modifier.padding(top = 6.dp))
            } else {
                path(Modifier.padding(top = 6.dp))
            }
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ListActions(vm, state, wall = wall.takeIf { canWall }, onFind = { finding = true })
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (wall) {
                    MediaWall(
                        state = state,
                        gridState = gridState,
                        firstItem = firstItem,
                        leftAt = leftAt,
                        onFocus = { _, _ -> },
                        onClick = vm::activateMedia,
                        onLongClick = vm::planDownload,
                        onRetry = browser::retry,
                    )
                } else {
                    MediaList(
                        state = state,
                        listState = listState,
                        firstItem = firstItem,
                        leftAt = leftAt,
                        overOf = overOf,
                        onFocus = { _, _ -> },
                        onClick = vm::activateMedia,
                        onLongClick = vm::planDownload,
                        onRetry = browser::retry,
                    )
                }
            }
            return@AppShell
        }
        // The sections, and beside them what can be done with the list on show.
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            sections(Modifier.weight(1f))
            ListActions(vm, state, wall = wall.takeIf { canWall }, onFind = { finding = true })
        }
        // Where this list is, once something has been opened: "Drama › Harbour Lights › Season 1".
        if (state.stack.size > 1) path(Modifier.padding(start = 6.dp, top = 6.dp))
        Row(Modifier.weight(1f).padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            if (state.section.hasCategories && state.stack.size == 1) {
                val side = Modifier.width(200.dp).fillMaxHeight()
                when {
                    state.categoriesLoading -> Text("Fetching categories…", style = Cobalt.Small, modifier = side)
                    state.categoriesError != null -> Text(Messages.portal(state.categoriesError!!).title, style = Cobalt.Small.copy(color = Cobalt.Warn), modifier = side)
                    else -> CategoryRail(
                        shelf,
                        state.categoryId,
                        rail,
                        onChoose = vm::selectMediaCategory,
                        onPin = onPin,
                        onEdit = { vm.editCategories(categories) },
                        modifier = side,
                        onOk = { vm.selectMediaCategory(it); intoList++ },
                    )
                }
            }
            val onFocus: (Int, MediaItem) -> Unit = { index, item ->
                focused = item
                if (index >= state.top.items.size - 6) browser.loadMore()
            }
            Box(Modifier.weight(1f).fillMaxHeight()) {
                if (wall) {
                    MediaWall(
                        state = state,
                        gridState = gridState,
                        firstItem = firstItem,
                        leftAt = leftAt,
                        onFocus = onFocus,
                        returnTo = focused?.id,
                        returnFocus = asked,
                        onClick = vm::activateMedia,
                        onLongClick = vm::planDownload,
                        onRetry = browser::retry,
                    )
                } else {
                    MediaList(
                        state = state,
                        listState = listState,
                        firstItem = firstItem,
                        leftAt = leftAt,
                        overOf = overOf,
                        onFocus = onFocus,
                        returnTo = focused?.id,
                        returnFocus = asked,
                        onClick = vm::activateMedia,
                        onLongClick = vm::planDownload,
                        onRetry = browser::retry,
                    )
                }
            }
            val about = focused ?: state.top.items.firstOrNull()
            // The wall has the poster already: beside it, the words, and more of the wall.
            Details(about, about?.let { leftAt[it.id] }, poster = !wall, modifier = Modifier.width(if (wall) 216.dp else 300.dp).fillMaxHeight())
        }
    }
    if (finding) {
        FindInSection(
            state,
            onFind = { text -> finding = false; browser.find(text) },
            onDismiss = { finding = false },
        )
    }
}

/**
 * What can be done with the list on show, wherever in the section it is:
 * look for a title in the category it is in, save the list, see what is saving.
 */
@Composable
private fun ListActions(vm: AppViewModel, state: LibraryUi, wall: Boolean?, onFind: () -> Unit) {
    val find = "Search ${state.section.title}"
    if (LocalLayout.current.compact) {
        CobaltSurface(
            onClick = onFind,
            modifier = Modifier.semantics { contentDescription = find },
            container = Cobalt.Raised,
        ) {
            Icon(Glyph.SEARCH, Modifier.padding(horizontal = 10.dp, vertical = 7.dp), size = 18.dp)
        }
    } else {
        CobaltButton(find, onClick = onFind, compact = true)
    }
    if (!state.section.live && state.top.items.isNotEmpty()) {
        CobaltButton("↓ Download all", onClick = vm::planDownloadAll, compact = true)
    }
    // Posters or a list, where there are posters to show: the button names the other one.
    if (wall != null) {
        if (LocalLayout.current.compact) GlyphButton(if (wall) Glyph.LIST else Glyph.GRID, if (wall) "Show as a list" else "Show as posters") { vm.showPosterWall(!wall) }
        else CobaltButton(if (wall) "List" else "Posters", onClick = { vm.showPosterWall(!wall) }, style = ButtonStyle.Ghost, compact = true)
    }
    // A TV has Downloads on its top bar; a phone's bar has no room for it.
    if (LocalLayout.current.compact) CobaltButton("Downloads", onClick = vm::openTransfers, style = ButtonStyle.Ghost, compact = true)
}

/** Asks what to look for in the category of [state]; the keyboard's Done, or Find, sends it. */
@Composable
private fun FindInSection(state: LibraryUi, onFind: (String) -> Unit, onDismiss: () -> Unit) {
    val all = state.within == state.section.title
    var text by remember { mutableStateOf("") }
    val box = remember { FocusRequester() }
    val touch = LocalLayout.current.touch
    val enough = text.trim().length >= 2
    val send = { if (enough) onFind(text) }
    LaunchedEffect(Unit) {
        if (touch) return@LaunchedEffect
        withFrameNanos { }
        runCatching { box.requestFocus() }
    }
    Overlay(onDismiss = onDismiss, maxWidth = 520.dp) {
        Text("Search ${state.within}", style = Cobalt.H2)
        TvTextField(
            "Title",
            text,
            { text = it },
            modifier = Modifier.padding(top = 12.dp),
            placeholder = if (touch) "Tap to type" else "OK to type",
            note = (if (all) "Looks through every category of ${state.within}." else "Looks through ${state.within} only.") + " Back returns to this list.",
            outerRequester = box,
            onDone = send,
        )
        Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CobaltButton("Find", onClick = send, style = ButtonStyle.Primary, enabled = enough)
            CobaltButton("Cancel", onClick = onDismiss, style = ButtonStyle.Ghost)
        }
    }
}

@Composable
private fun MediaList(
    state: LibraryUi,
    listState: androidx.compose.foundation.lazy.LazyListState,
    firstItem: FocusRequester,
    /** Where each title that was left part-way was left, by id. */
    leftAt: Map<String, Resume>,
    /** What a title belongs to, where the list does not already say. */
    overOf: (MediaItem) -> String?,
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
                over = overOf(item),
                left = leftAt[item.id],
            )
        }
        if (level.loading) item { Text("Loading more…", style = Cobalt.Small, modifier = Modifier.padding(12.dp)) }
        level.error?.let { error -> item { LoadFailed(error, onRetry) } }
    }
}

@Composable
private fun LoadFailed(error: PortalError, onRetry: () -> Unit) {
    Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(Messages.portal(error).title, style = Cobalt.Small.copy(color = Cobalt.Warn), modifier = Modifier.padding(end = 12.dp))
        CobaltButton("Try again", onClick = onRetry)
    }
}

/**
 * The titles as a wall of posters, as many across as fit: what a TV has the
 * room for. It loads, lands and hands focus back as the list does.
 */
@Composable
private fun MediaWall(
    state: LibraryUi,
    gridState: LazyGridState,
    firstItem: FocusRequester,
    leftAt: Map<String, Resume>,
    onFocus: (Int, MediaItem) -> Unit,
    onClick: (MediaItem) -> Unit,
    onLongClick: (MediaItem) -> Unit,
    onRetry: () -> Unit,
    returnTo: String? = null,
    returnFocus: FocusRequester? = null,
) {
    val level = state.top
    if (level.items.isEmpty()) {
        EmptyList(state.section, level, onRetry)
        return
    }
    LazyVerticalGrid(
        // A phone's posters are a thumb wide: three across, held upright.
        columns = GridCells.Adaptive(if (LocalLayout.current.compact) 104.dp else 84.dp),
        state = gridState,
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(8.dp),
    ) {
        itemsIndexed(level.items, key = { _, it -> it.id }) { index, item ->
            PosterCard(
                item,
                left = leftAt[item.id],
                modifier = (if (index == 0) Modifier.focusRequester(firstItem) else Modifier)
                    .then(if (returnFocus != null && item.id == returnTo) Modifier.focusRequester(returnFocus) else Modifier)
                    .onFocusChanged { if (it.isFocused) onFocus(index, item) },
                onClick = { onClick(item) },
                onLongClick = if (item.section.live) null else ({ onLongClick(item) }),
            )
        }
        if (level.loading) item(span = { GridItemSpan(maxLineSpan) }) { Text("Loading more…", style = Cobalt.Small, modifier = Modifier.padding(12.dp)) }
        level.error?.let { error -> item(span = { GridItemSpan(maxLineSpan) }) { LoadFailed(error, onRetry) } }
    }
}

/** A poster with its title under it; along the poster's foot, how far through it was left. */
@Composable
private fun PosterCard(item: MediaItem, left: Resume?, modifier: Modifier, onLongClick: (() -> Unit)?, onClick: () -> Unit) {
    CobaltSurface(onClick = onClick, onLongClick = onLongClick, modifier = modifier.fillMaxWidth(), container = Cobalt.Surface, focusedScale = 1.05f) {
        Column {
            Box {
                Poster(item, Modifier.fillMaxWidth().aspectRatio(2f / 3f))
                if (!item.playable) {
                    // Something to open rather than play: a series, a season, an album.
                    Text(
                        "›",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = Cobalt.Text,
                        modifier = Modifier.align(Alignment.TopEnd).padding(5.dp).clip(RoundedCornerShape(6.dp)).background(Cobalt.Panel).padding(horizontal = 7.dp, vertical = 1.dp),
                    )
                }
                if (left != null) ProgressLine(left.fraction, Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 5.dp, vertical = 5.dp), height = 4.dp)
            }
            Text(
                item.title,
                fontSize = 13.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.SemiBold,
                minLines = 2,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 7.dp, vertical = 6.dp),
            )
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
            level.loading || !level.done -> Text(if (level.found) "Looking for ${level.title}…" else "Fetching ${level.title}…", style = Cobalt.H2)
            level.found -> Text("Nothing found for ${level.title}", style = Cobalt.H2)
            else -> Text("Nothing here", style = Cobalt.H2)
        }
    }
}

/**
 * A poster, the title, and a line of what it is; for a title that was [left]
 * part-way, how far through and how much is left instead. [over] is what the
 * title belongs to, in small above it, where the list does not say: an
 * episode's series and season.
 */
@Composable
internal fun MediaRow(
    item: MediaItem,
    modifier: Modifier,
    onLongClick: (() -> Unit)? = null,
    over: String? = null,
    left: Resume? = null,
    onClick: () -> Unit,
) {
    CobaltSurface(onClick = onClick, onLongClick = onLongClick, modifier = modifier.fillMaxWidth(), container = Cobalt.Surface, focusedScale = 1.02f) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Poster(item, Modifier.size(40.dp, 60.dp))
            Column(Modifier.weight(1f)) {
                if (over != null) Text(over, style = Cobalt.Small, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(item.title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val meta = meta(item)
                if (left != null) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        ProgressLine(left.fraction, Modifier.width(96.dp), height = 4.dp)
                        Text(leftText(left), style = Cobalt.Small, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                } else if (meta.isNotEmpty()) {
                    Text(meta, style = Cobalt.Small, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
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

/** The focused title, as a details page sets it out; with its [poster], unless the list beside it is of posters. */
@Composable
private fun Details(item: MediaItem?, left: Resume?, poster: Boolean, modifier: Modifier) {
    Column(modifier) {
        if (item == null) return@Column
        if (poster && item.poster != null) Poster(item, Modifier.fillMaxWidth(0.62f).aspectRatio(2f / 3f).padding(bottom = 12.dp))
        if (left != null && left.under.isNotEmpty()) Text(left.under, style = Cobalt.Small, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(item.title, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        val meta = meta(item)
        if (meta.isNotEmpty()) Text(meta, fontSize = 14.sp, color = Cobalt.AccentBright, modifier = Modifier.padding(top = 4.dp))
        if (left != null) {
            ProgressLine(left.fraction, Modifier.fillMaxWidth().padding(top = 8.dp), height = 4.dp)
            Text(leftText(left), style = Cobalt.Small, modifier = Modifier.padding(top = 4.dp))
        }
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

/** "42 min left", or "Left at 1:05:09" where the length is not known. */
internal fun leftText(left: Resume): String {
    val remaining = left.lengthMs - left.positionMs
    if (left.lengthMs <= 0 || remaining <= 0) return "Left at ${formatPosition(left.positionMs)}"
    val minutes = (remaining + 59_999) / 60_000
    return if (minutes >= 120) "${minutes / 60} h ${minutes % 60} min left" else "$minutes min left"
}
