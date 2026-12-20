package io.cobalt.tv.browse

/**
 * Which categories the user keeps at the top, and which they never want to
 * see. A category is one or the other or neither: pinning one that is hidden
 * shows it again, hiding one that is pinned unpins it.
 */
data class CategoryPrefs(
    /** Pinned ids, in the order they were pinned. */
    val pinned: List<String> = emptyList(),
    val hidden: Set<String> = emptySet(),
) {
    fun isPinned(id: String): Boolean = id in pinned

    fun isHidden(id: String): Boolean = id in hidden

    fun withPinned(id: String, on: Boolean): CategoryPrefs = when {
        on && id in pinned -> this
        on -> copy(pinned = pinned + id, hidden = hidden - id)
        else -> copy(pinned = pinned - id)
    }

    fun withHidden(id: String, on: Boolean): CategoryPrefs = when {
        on -> copy(pinned = pinned - id, hidden = hidden + id)
        else -> copy(hidden = hidden - id)
    }

    /**
     * The pinned [id] one place towards the top ([by] below 0) or the bottom
     * (above 0) of the pinned ones, past the nearest that [present] says is
     * in the list on show: a pin for a category the portal no longer sends
     * keeps its place without being in the way. Unchanged where [id] is not
     * pinned, or has no such neighbour on that side.
     */
    fun moved(id: String, by: Int, present: (String) -> Boolean = { true }): CategoryPrefs {
        val from = pinned.indexOf(id)
        if (from < 0 || by == 0) return this
        val step = if (by < 0) -1 else 1
        var to = from + step
        while (to in pinned.indices && !present(pinned[to])) to += step
        if (to !in pinned.indices) return this
        val next = pinned.toMutableList()
        next.removeAt(from)
        next.add(to, id)
        return copy(pinned = next)
    }

    /** One id to a line: `+id` pinned, `-id` hidden. Pinned lines keep their order. */
    fun encode(): String =
        (pinned.map { "+$it" } + hidden.sorted().map { "-$it" }).joinToString("\n")

    companion object {
        /** What [encode] wrote; anything else in [text] is skipped. */
        fun decode(text: String?): CategoryPrefs {
            val pinned = LinkedHashSet<String>()
            val hidden = LinkedHashSet<String>()
            text.orEmpty().lineSequence().forEach { line ->
                val id = line.drop(1)
                if (id.isEmpty()) return@forEach
                when (line.first()) {
                    '+' -> pinned += id
                    '-' -> hidden += id
                }
            }
            // A line of each for one id: pinned wins, as the later choice would have.
            return CategoryPrefs(pinned.toList(), hidden - pinned)
        }
    }
}

/** A category as a list shows it: a live genre, or a section's category. */
data class CategoryEntry(
    val id: String,
    val title: String,
    /** How many channels it holds, where that is known. */
    val count: Int? = null,
)

/**
 * A portal's categories set out the way the user wants them: the ones that
 * are always there, then the pinned, then the rest as the portal orders them.
 * The hidden ones are kept apart, for the screen where they can be shown again.
 */
data class CategoryShelf(
    /** All, Favourites, Recent: never pinned, never hidden. */
    val fixed: List<CategoryEntry> = emptyList(),
    val pinned: List<CategoryEntry> = emptyList(),
    val rest: List<CategoryEntry> = emptyList(),
    val hidden: List<CategoryEntry> = emptyList(),
) {
    /** What a list of categories shows, top to bottom. */
    val shown: List<CategoryEntry> get() = fixed + pinned + rest

    val isEmpty: Boolean get() = shown.isEmpty() && hidden.isEmpty()

    /** The shown category with [id], or null if there is none or it is hidden. */
    fun find(id: String?): CategoryEntry? = shown.firstOrNull { it.id == id }

    fun isFixed(id: String): Boolean = fixed.any { it.id == id }

    fun isPinned(id: String): Boolean = pinned.any { it.id == id }

    /**
     * Only the categories whose title has every word of [text], whatever
     * the case; the whole shelf for a blank [text].
     */
    fun matching(text: String): CategoryShelf {
        val words = text.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return this
        fun List<CategoryEntry>.matches() = filter { entry -> words.all { entry.title.lowercase().contains(it) } }
        return CategoryShelf(fixed.matches(), pinned.matches(), rest.matches(), hidden.matches())
    }

    companion object {
        /**
         * Sets [entries] out by [prefs]. Entries with an id in [fixedIds]
         * stay at the top in the order given, whatever [prefs] says of them.
         * Pinned ones follow in the order they were pinned. An id in [prefs]
         * that no entry has is left alone: the portal may bring it back.
         */
        fun arrange(entries: List<CategoryEntry>, prefs: CategoryPrefs, fixedIds: Set<String> = emptySet()): CategoryShelf {
            val byId = entries.associateBy { it.id }
            val fixed = entries.filter { it.id in fixedIds }
            val pinned = prefs.pinned.filter { it !in fixedIds }.mapNotNull { byId[it] }
            val pinnedIds = pinned.mapTo(HashSet()) { it.id }
            val others = entries.filter { it.id !in fixedIds && it.id !in pinnedIds }
            return CategoryShelf(
                fixed = fixed,
                pinned = pinned,
                rest = others.filter { it.id !in prefs.hidden },
                hidden = others.filter { it.id in prefs.hidden },
            )
        }
    }
}
