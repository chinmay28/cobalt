package io.cobalt.tv.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import io.cobalt.stalker.MediaCategory
import io.cobalt.tv.AppViewModel
import io.cobalt.tv.CategoryList
import io.cobalt.tv.LibraryUi
import io.cobalt.tv.browse.CategoryEntry
import io.cobalt.tv.browse.CategoryPrefs
import io.cobalt.tv.browse.CategoryShelf
import io.cobalt.tv.browse.ResumeBook
import io.cobalt.tv.ui.components.ButtonStyle
import io.cobalt.tv.ui.components.CobaltButton
import io.cobalt.tv.ui.components.CobaltSurface
import io.cobalt.tv.ui.components.Glyph
import io.cobalt.tv.ui.components.Icon
import io.cobalt.tv.ui.components.Overlay
import io.cobalt.tv.ui.components.TvTextField
import io.cobalt.tv.ui.theme.Cobalt
import io.cobalt.tv.ui.theme.LocalLayout

/**
 * A media section's categories set out by what is pinned and hidden in it.
 * What was left part-way comes first, once there are [partWay] titles of it
 * in the section; then "All", which stays put.
 */
fun mediaShelf(ui: LibraryUi, prefs: CategoryPrefs, partWay: Int = 0): CategoryShelf {
    if (ui.categories.isEmpty()) return CategoryShelf()
    val resume = listOfNotNull(CategoryEntry(ResumeBook.CATEGORY_ID, ResumeBook.CATEGORY_TITLE, partWay).takeIf { partWay > 0 })
    return CategoryShelf.arrange(
        resume + ui.categories.map { CategoryEntry(it.id, it.title) },
        prefs,
        fixedIds = setOf(ResumeBook.CATEGORY_ID, MediaCategory.ALL),
    )
}

/**
 * A focus target that says whether it is on screen. A list scrolls its items
 * away, and sending focus to one that is gone is an error: ask [attached]
 * first. Put [Mark] in the item's content.
 */
class Landing {
    val requester = FocusRequester()
    private val on: MutableState<Boolean> = mutableStateOf(false)
    val attached: Boolean get() = on.value

    @Composable
    fun Mark() {
        DisposableEffect(this) {
            on.value = true
            onDispose { on.value = false }
        }
    }
}

/**
 * The D-pad coming into a list from the side lands on [landing] rather than
 * on whatever happens to be level with where it came from: the chosen
 * category, the channel playing. Focus asked for by name is left alone.
 */
@OptIn(ExperimentalComposeUiApi::class)
fun Modifier.landsOn(landing: Landing): Modifier = this
    .focusProperties {
        enter = { direction ->
            val sideways = direction == FocusDirection.Left || direction == FocusDirection.Right
            if (sideways && landing.attached) landing.requester else FocusRequester.Default
        }
    }
    .focusGroup()

/** One category: its name, a pin if it is pinned, and how much it holds. */
@Composable
private fun CategoryItem(
    entry: CategoryEntry,
    selected: Boolean,
    pinned: Boolean,
    modifier: Modifier = Modifier,
    muted: Boolean = false,
    /** Across the width it is given, the count at the far end; or only as wide as it needs, as a chip. */
    fill: Boolean = true,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    CobaltSurface(
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = modifier,
        container = if (selected) Cobalt.Raised else Color.Transparent,
        border = if (selected) Cobalt.Accent else Color.Transparent,
        focusedScale = 1.03f,
    ) {
        Row(
            (if (fill) Modifier.fillMaxWidth() else Modifier).padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            if (pinned) Icon(Glyph.PIN, size = 12.dp, tint = Cobalt.AccentBright)
            Text(
                entry.title,
                fontSize = 15.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = if (selected) Cobalt.Text else if (muted) Cobalt.Faint else Cobalt.Muted,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                modifier = if (fill) Modifier.weight(1f) else Modifier,
            )
            entry.count?.let {
                Text(it.toString(), fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = Cobalt.Faint, maxLines = 1, softWrap = false)
            }
        }
    }
}

@Composable
private fun Kicker(text: String, modifier: Modifier = Modifier) {
    Text(text.uppercase(), fontSize = 11.sp, letterSpacing = 1.1.sp, color = Cobalt.Faint, fontWeight = FontWeight.SemiBold, modifier = modifier)
}

/**
 * The categories down the side of a TV screen: the fixed ones, the pinned,
 * then the rest. Focus chooses, as tabs do; OK goes on to the list
 * ([onOk]); hold OK pins or unpins; "Pin & hide" opens the whole list to set
 * out. Coming back from the list, focus returns to the chosen category.
 */
@Composable
fun CategoryRail(
    shelf: CategoryShelf,
    selectedId: String?,
    landing: Landing,
    onChoose: (String) -> Unit,
    onPin: (CategoryEntry) -> Unit,
    onEdit: () -> Unit,
    modifier: Modifier = Modifier,
    onOk: (String) -> Unit = onChoose,
) {
    val state = rememberLazyListState()
    LazyColumn(
        modifier.landsOn(landing),
        state = state,
        verticalArrangement = Arrangement.spacedBy(3.dp),
        contentPadding = PaddingValues(4.dp),
    ) {
        fun rows(entries: List<CategoryEntry>, pinned: Boolean, canPin: Boolean) {
            items(entries, key = { it.id }) { entry ->
                val selected = entry.id == selectedId
                if (selected) landing.Mark()
                CategoryItem(
                    entry,
                    selected = selected,
                    pinned = pinned,
                    onClick = { onOk(entry.id) },
                    onLongClick = if (canPin) ({ onPin(entry) }) else null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(if (selected) Modifier.focusRequester(landing.requester) else Modifier)
                        // Focus chooses on a TV; a tap, on a touch screen.
                        .onFocusChanged { if (it.isFocused && !selected) onChoose(entry.id) },
                )
            }
        }
        rows(shelf.fixed, pinned = false, canPin = false)
        if (shelf.pinned.isNotEmpty()) {
            item(key = "cobalt:kicker:pinned") { Kicker("Pinned", Modifier.padding(start = 12.dp, top = 8.dp, bottom = 2.dp)) }
            rows(shelf.pinned, pinned = true, canPin = true)
            if (shelf.rest.isNotEmpty()) item(key = "cobalt:kicker:rest") { Kicker("More", Modifier.padding(start = 12.dp, top = 8.dp, bottom = 2.dp)) }
        }
        rows(shelf.rest, pinned = false, canPin = true)
        item(key = "cobalt:edit") {
            CobaltButton("Pin & hide…", onClick = onEdit, style = ButtonStyle.Ghost, compact = true, modifier = Modifier.padding(top = 8.dp))
        }
        if (shelf.hidden.isNotEmpty()) {
            item(key = "cobalt:hidden") {
                Text("${shelf.hidden.size} hidden", style = Cobalt.Small, modifier = Modifier.padding(start = 12.dp, top = 2.dp))
            }
        }
    }
}

/**
 * The categories on a phone: chips to swipe through, the fixed and pinned
 * ones first. The first chip opens the whole list, to pick from by name and
 * to pin and hide. A long press on a chip pins or unpins it.
 */
@Composable
fun CategoryChips(
    shelf: CategoryShelf,
    selectedId: String?,
    onChoose: (String) -> Unit,
    onPin: (CategoryEntry) -> Unit,
    onEdit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state = rememberLazyListState()
    // The chosen one in view, when it was chosen from the full list.
    LaunchedEffect(selectedId, shelf.shown.size) {
        val at = shelf.shown.indexOfFirst { it.id == selectedId }
        if (at >= 0 && state.layoutInfo.visibleItemsInfo.none { it.key == selectedId }) state.scrollToItem(at + 1)
    }
    LazyRow(modifier, state = state, horizontalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(vertical = 4.dp)) {
        item(key = "cobalt:edit") {
            CobaltSurface(
                onClick = onEdit,
                modifier = Modifier.semantics { contentDescription = "All categories" },
                container = Cobalt.Raised,
                focusedScale = 1.03f,
            ) {
                Row(
                    Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Icon(Glyph.LIST, size = 15.dp, tint = Cobalt.Text)
                    Text("Categories", fontSize = 15.sp, maxLines = 1)
                }
            }
        }
        items(shelf.shown, key = { it.id }) { entry ->
            CategoryItem(
                entry.copy(count = null),
                selected = entry.id == selectedId,
                pinned = shelf.isPinned(entry.id),
                fill = false,
                onClick = { onChoose(entry.id) },
                onLongClick = if (shelf.isFixed(entry.id)) null else ({ onPin(entry) }),
            )
        }
    }
}

/** The sheet for whichever list of categories is being set out, over the screen on show. */
@Composable
fun CategorySheets(vm: AppViewModel) {
    val list = vm.categorySheet ?: return
    when (list) {
        CategoryList.Live -> {
            val shelf by vm.liveShelf.collectAsState()
            CategorySheet(
                title = "Live TV categories",
                note = "Pinned categories go to the top. A hidden one leaves the list, and its channels leave All; " +
                    "search and channel numbers still find them.",
                shelf = shelf,
                selectedId = vm.selectedGenreId,
                onChoose = { vm.selectGenre(it); vm.closeCategories() },
                onPin = { vm.togglePinned(list, it.id, it.title) },
                onHide = { vm.toggleHidden(list, it.id, it.title) },
                onMove = { entry, by -> vm.movePinned(list, entry.id, by) },
                onDismiss = vm::closeCategories,
            )
        }
        is CategoryList.Media -> {
            val browser = vm.library ?: return
            val ui by browser.ui.collectAsState()
            val state = ui?.takeIf { it.section == list.section } ?: return
            val prefs by vm.categoryPrefs(list).collectAsState()
            val resume by vm.resume.collectAsState()
            val partWay = resume.count { it.item.section == list.section }
            CategorySheet(
                title = "${list.section.title} categories",
                note = "Pinned categories go to the top. A hidden one leaves the list; search still finds what is in it.",
                shelf = remember(state.categories, prefs, partWay) { mediaShelf(state, prefs, partWay) },
                selectedId = state.categoryId,
                onChoose = { vm.selectMediaCategory(it); vm.closeCategories() },
                onPin = { vm.togglePinned(list, it.id, it.title) },
                onHide = { vm.toggleHidden(list, it.id, it.title) },
                onMove = { entry, by -> vm.movePinned(list, entry.id, by) },
                onDismiss = vm::closeCategories,
            )
        }
    }
}

/**
 * Every category of a list, hidden ones too, to pick from and to set out:
 * a box to find one by name, Pin and Hide beside each, and beside a pinned
 * one the arrows that move it up and down among the pinned. Choosing one
 * closes the sheet.
 */
@Composable
private fun CategorySheet(
    title: String,
    note: String,
    shelf: CategoryShelf,
    selectedId: String?,
    onChoose: (String) -> Unit,
    onPin: (CategoryEntry) -> Unit,
    onHide: (CategoryEntry) -> Unit,
    onMove: (CategoryEntry, Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val layout = LocalLayout.current
    var find by remember { mutableStateOf("") }
    val found = remember(shelf, find) { shelf.matching(find) }
    val start = remember { FocusRequester() }
    val done = remember { FocusRequester() }
    // Opens on the chosen category, a little down from the top.
    val opensAt = remember { shelf.shown.indexOfFirst { it.id == selectedId }.coerceAtLeast(0) }
    val list = rememberLazyListState(initialFirstVisibleItemIndex = (opensAt - 2).coerceAtLeast(0))
    LaunchedEffect(Unit) {
        if (layout.touch) return@LaunchedEffect
        withFrameNanos { }
        if (runCatching { start.requestFocus() }.isFailure) runCatching { done.requestFocus() }
    }

    val heading: @Composable () -> Unit = {
        Text("CATEGORIES", fontSize = 12.sp, letterSpacing = 1.2.sp, color = Cobalt.AccentBright, fontWeight = FontWeight.SemiBold)
        Text(title, style = Cobalt.H2, modifier = Modifier.padding(top = 2.dp))
        TvTextField(
            label = "Find a category",
            value = find,
            onValueChange = { find = it },
            placeholder = if (layout.touch) "Tap to type" else "OK to type",
            modifier = Modifier.padding(top = 10.dp),
        )
    }
    val rows: @Composable (Modifier) -> Unit = { modifier ->
        LazyColumn(
            modifier,
            state = list,
            verticalArrangement = Arrangement.spacedBy(3.dp),
            contentPadding = PaddingValues(4.dp),
        ) {
            fun rows(entries: List<CategoryEntry>, pinned: Boolean = false, hidden: Boolean = false, fixed: Boolean = false) {
                items(entries, key = { it.id }) { entry ->
                    // The order is of all the pinned, whichever of them the box above has left in view.
                    val place = if (pinned) shelf.pinned.indexOfFirst { it.id == entry.id } else -1
                    SheetRow(
                        entry = entry,
                        selected = entry.id == selectedId,
                        pinned = pinned,
                        hidden = hidden,
                        fixed = fixed,
                        canMoveUp = place > 0,
                        canMoveDown = place >= 0 && place < shelf.pinned.lastIndex,
                        modifier = if (entry.id == selectedId) Modifier.focusRequester(start) else Modifier,
                        onChoose = { onChoose(entry.id) },
                        onPin = { onPin(entry) },
                        onHide = { onHide(entry) },
                        onMove = { by -> onMove(entry, by) },
                    )
                }
            }
            rows(found.fixed, fixed = true)
            section("Pinned", found.pinned.size)
            rows(found.pinned, pinned = true)
            section(if (found.pinned.isEmpty()) "Categories" else "More", found.rest.size)
            rows(found.rest)
            section("Hidden", found.hidden.size)
            rows(found.hidden, hidden = true)
            if (found.isEmpty) item(key = "cobalt:none") { Text("No category like “${find.trim()}”", style = Cobalt.Small, modifier = Modifier.padding(12.dp)) }
        }
    }
    val footer: @Composable () -> Unit = {
        Text(note, style = Cobalt.Small, modifier = Modifier.padding(top = 10.dp))
        CobaltButton("Done", onClick = onDismiss, style = ButtonStyle.Primary, modifier = Modifier.padding(top = 12.dp).focusRequester(done))
    }

    if (layout.compact) {
        // A phone: one column, the list between the box to find in and Done.
        Overlay(onDismiss = onDismiss, maxWidth = 640.dp) {
            heading()
            rows(Modifier.padding(top = 10.dp).fillMaxWidth().heightIn(max = 400.dp))
            footer()
        }
    } else {
        // A TV is wide and short: the list gets the screen's height, with what goes with it beside it.
        Overlay(onDismiss = onDismiss, maxWidth = 780.dp) {
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                Column(Modifier.width(250.dp)) {
                    heading()
                    footer()
                }
                rows(Modifier.weight(1f).heightIn(max = 380.dp))
            }
        }
    }
}

private fun LazyListScope.section(title: String, count: Int) {
    if (count == 0) return
    item(key = "cobalt:kicker:$title") { Kicker("$title  $count", Modifier.padding(start = 12.dp, top = 8.dp, bottom = 2.dp)) }
}

@Composable
private fun SheetRow(
    entry: CategoryEntry,
    selected: Boolean,
    pinned: Boolean,
    hidden: Boolean,
    fixed: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    modifier: Modifier,
    onChoose: () -> Unit,
    onPin: () -> Unit,
    onHide: () -> Unit,
    onMove: (Int) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        CategoryItem(
            entry,
            selected = selected,
            pinned = pinned,
            muted = hidden,
            // A hidden category is shown before it is opened: OK on it shows it.
            onClick = if (hidden) onHide else onChoose,
            modifier = modifier.weight(1f),
        )
        when {
            fixed -> Unit
            // A pinned one is moved among the pinned; to hide it, unpin it first.
            pinned -> {
                ArrowButton(Glyph.UP, "Move ${entry.title} up", canMoveUp) { onMove(-1) }
                ArrowButton(Glyph.DOWN, "Move ${entry.title} down", canMoveDown) { onMove(+1) }
                SmallButton("Unpin", "Unpin ${entry.title}", onPin)
            }
            else -> {
                SmallButton("Pin", "Pin ${entry.title}", onPin)
                SmallButton(if (hidden) "Show" else "Hide", "${if (hidden) "Show" else "Hide"} ${entry.title}", onHide)
            }
        }
    }
}

/**
 * Up or down, as a drawn arrow. Faint where there is nowhere to go, but
 * still there to press: the remote's focus stays on it as its row reaches
 * the top, rather than being thrown off a button that went away.
 */
@Composable
private fun ArrowButton(glyph: Glyph, describes: String, canMove: Boolean, onClick: () -> Unit) {
    CobaltSurface(
        onClick = onClick,
        modifier = Modifier.semantics { contentDescription = describes },
        shape = RoundedCornerShape(8.dp),
        container = Color.Transparent,
        focusedScale = 1.04f,
    ) {
        Icon(glyph, Modifier.padding(horizontal = 9.dp, vertical = 8.dp), size = 14.dp, tint = if (canMove) Cobalt.Text else Cobalt.Faint)
    }
}

@Composable
private fun SmallButton(text: String, describes: String, onClick: () -> Unit) {
    CobaltSurface(
        onClick = onClick,
        modifier = Modifier.semantics { contentDescription = describes },
        shape = RoundedCornerShape(8.dp),
        container = Color.Transparent,
        focusedScale = 1.04f,
    ) {
        Text(text, fontSize = 13.sp, maxLines = 1, softWrap = false, modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp))
    }
}
