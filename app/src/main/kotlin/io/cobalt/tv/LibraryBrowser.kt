package io.cobalt.tv

import io.cobalt.stalker.MediaCategory
import io.cobalt.stalker.MediaItem
import io.cobalt.stalker.MediaLibrary
import io.cobalt.stalker.MediaQuery
import io.cobalt.stalker.MediaSection
import io.cobalt.stalker.PortalError
import io.cobalt.stalker.portalError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Where the user is in a media section: its categories, and a stack of lists
 * from the category down (a series, its seasons, a season's episodes). Lists
 * load a page at a time as the user nears their end.
 *
 * Every change is published as one [LibraryUi] on [ui]. Loads are cancelled
 * when what they were for is left: another section, another category, or a
 * level popped.
 */
class LibraryBrowser(
    private val library: MediaLibrary,
    private val scope: CoroutineScope,
) {
    private val _ui = MutableStateFlow<LibraryUi?>(null)

    /** Null until a section is opened. */
    val ui: StateFlow<LibraryUi?> = _ui.asStateFlow()

    private var categoriesJob: Job? = null
    private var pageJob: Job? = null

    /** Opens [section] at its first category (or its one list, for sections without). */
    fun open(section: MediaSection) {
        cancelLoads()
        val root = Level(section.title, MediaQuery(section))
        _ui.value = LibraryUi(section, categories = emptyList(), categoriesLoading = section.hasCategories, stack = listOf(root))
        if (section.hasCategories) {
            categoriesJob = scope.launch {
                val result = library.categories(section)
                val categories = result.getOrNull().orEmpty()
                _ui.update { ui ->
                    if (ui?.section != section) return@update ui
                    ui.copy(categories = categories, categoriesLoading = false, categoriesError = result.portalError())
                }
                categories.firstOrNull()?.let { selectCategory(it.id) }
            }
        } else {
            loadMore()
        }
    }

    /**
     * Opens [section] at what the portal finds for [text], as its one list:
     * where a series picked from search opens, so Back walks up it as usual.
     */
    fun search(section: MediaSection, text: String) {
        cancelLoads()
        val root = Level("“$text”", MediaQuery(section, search = text), found = true)
        _ui.value = LibraryUi(section, categories = emptyList(), stack = listOf(root))
        loadMore()
    }

    /**
     * Lists what [text] finds in the category on show and no further, above
     * wherever the user is: in the category, in a series opened from it. Back
     * returns there. All is the whole section, so only there, or in a section
     * with no categories, is every category looked through. A category the
     * app made up, as what was left part-way is, is in hand and is searched
     * here by title; any other is the portal's to search.
     *
     * Asked again from what was found, the new answer takes the old one's
     * place rather than piling up on it.
     *
     * False, and nothing changes, for blank text or before a section is open.
     */
    fun find(text: String): Boolean {
        val ui = _ui.value ?: return false
        val wanted = text.trim()
        if (wanted.isEmpty()) return false
        pageJob?.cancel()
        val under = (if (ui.top.found) ui.stack.dropLast(1) else ui.stack)
            // A level left mid-load is loaded again when shown.
            .let { below -> if (below.isEmpty()) below else below.dropLast(1) + below.last().copy(loading = false) }
        val category = ui.stack.first()
        val found = if (category.local && !category.found) {
            val items = category.items.filter { it.title.contains(wanted, ignoreCase = true) }
            Level("“$wanted”", category.query, items = items, done = true, local = true, found = true)
        } else {
            Level("“$wanted”", MediaQuery(ui.section, categoryId = ui.categoryId ?: MediaCategory.ALL, search = wanted), found = true)
        }
        _ui.value = ui.copy(stack = under + found)
        loadMore()
        return true
    }

    /** Lists [categoryId] from its first page, leaving any series opened. */
    fun selectCategory(categoryId: String) {
        val ui = _ui.value ?: return
        if (ui.categoryId == categoryId && ui.stack.size == 1 && ui.top.items.isNotEmpty()) return
        pageJob?.cancel()
        val title = ui.categories.firstOrNull { it.id == categoryId }?.title ?: ui.section.title
        _ui.value = ui.copy(categoryId = categoryId, stack = listOf(Level(title, MediaQuery(ui.section, categoryId = categoryId))))
        loadMore()
    }

    /**
     * Lists [items] as the category [categoryId]: one the app makes up, as
     * what was left part-way is, rather than one of the portal's. The list is
     * whole as given and nothing is fetched for it. Already the category on
     * show, its list is replaced where it stands and whatever was opened from
     * it stays open.
     */
    fun showLocal(categoryId: String, title: String, items: List<MediaItem>) {
        val ui = _ui.value ?: return
        val root = Level(title, MediaQuery(ui.section, categoryId = categoryId), items = items, done = true, local = true)
        if (ui.categoryId == categoryId) {
            _ui.value = ui.copy(stack = listOf(root) + ui.stack.drop(1))
            return
        }
        pageJob?.cancel()
        _ui.value = ui.copy(categoryId = categoryId, stack = listOf(root))
    }

    /** The next page of the list on show, unless one is loading or there are no more. */
    fun loadMore() {
        val ui = _ui.value ?: return
        val level = ui.top
        if (level.loading || level.done) return
        val depth = ui.stack.size
        val query = level.query
        setTop { it.copy(loading = true, error = null) }
        pageJob = scope.launch {
            val result = library.items(query, level.nextPage)
            _ui.update { current ->
                // Only if the list asked about is still the one on show.
                if (current == null || current.stack.size != depth || current.top.query != query) return@update current
                val top = current.top
                val page = result.getOrNull()
                val next = if (page == null) {
                    top.copy(loading = false, error = result.portalError())
                } else {
                    val known = top.items.mapTo(HashSet()) { it.id }
                    val fresh = page.items.filter { it.id !in known }
                    val items = top.items + fresh
                    val total = page.total
                    top.copy(
                        items = items,
                        total = total,
                        nextPage = top.nextPage + 1,
                        loading = false,
                        done = fresh.isEmpty() || (total != null && items.size >= total),
                    )
                }
                current.copy(stack = current.stack.dropLast(1) + next)
            }
        }
    }

    /**
     * OK on [item]: returns it if it plays; otherwise opens what it holds
     * (seasons, episodes, files, tracks) and returns null.
     */
    fun activate(item: MediaItem): MediaItem? {
        if (item.playable) return item
        val ui = _ui.value ?: return null
        pageJob?.cancel()
        val level = when {
            item.episodes.isNotEmpty() -> Level(item.title, item.parent, items = item.episodeItems(), done = true, local = true)
            else -> Level(item.title, item.children() ?: return null)
        }
        _ui.value = ui.copy(stack = ui.stack + level)
        if (!level.done) loadMore()
        return null
    }

    /** Up a level. False at the top, where Back leaves the section. */
    fun back(): Boolean {
        val ui = _ui.value ?: return false
        if (ui.stack.size <= 1) return false
        pageJob?.cancel()
        val stack = ui.stack.dropLast(1)
        // A level left mid-load is loaded again when shown.
        _ui.value = ui.copy(stack = stack.dropLast(1) + stack.last().copy(loading = false))
        return true
    }

    fun retry() {
        setTop { it.copy(error = null) }
        loadMore()
    }

    private fun setTop(change: (Level) -> Level) {
        _ui.update { ui -> ui?.copy(stack = ui.stack.dropLast(1) + change(ui.top)) }
    }

    private fun cancelLoads() {
        categoriesJob?.cancel()
        pageJob?.cancel()
    }
}

data class LibraryUi(
    val section: MediaSection,
    val categories: List<MediaCategory>,
    val categoriesLoading: Boolean = false,
    val categoriesError: PortalError? = null,
    val categoryId: String? = null,
    /** From the category's list down to what is on show. Never empty. */
    val stack: List<Level>,
) {
    val top: Level get() = stack.last()

    /**
     * Where [LibraryBrowser.find] looks, by name: the category on show, or
     * the section where that is all of it.
     */
    val within: String
        get() = if (categoryId == null || categoryId == MediaCategory.ALL) section.title else stack.first().title

    /** Category, then each title opened: "Action › Night Shift › Season 1". */
    val path: List<String> get() = stack.map { it.title }

    /**
     * The titles opened to reach the list on show, outermost first: "Night
     * Shift", "Season 1". The category they were opened from is left out, and
     * so is a search and whatever lay under it, so a title is the same
     * folders deep however it was reached. These are the folders a download
     * from here goes under, and a folder saved twice finds what is already
     * there.
     */
    val opened: List<String>
        get() = stack.drop(maxOf(1, stack.indexOfLast { it.found } + 1)).map { it.title }
}

/** One list: what has loaded of it so far. */
data class Level(
    val title: String,
    val query: MediaQuery,
    val items: List<MediaItem> = emptyList(),
    val total: Int? = null,
    val nextPage: Int = 1,
    val loading: Boolean = false,
    val done: Boolean = false,
    val error: PortalError? = null,
    /** Made here rather than fetched: an older portal's numbered episodes, or what was left part-way. */
    val local: Boolean = false,
    /** What a search found, rather than a category or what a title holds. */
    val found: Boolean = false,
)
