package io.cobalt.tv.browse

import io.cobalt.stalker.MediaItem
import io.cobalt.stalker.MediaKind
import io.cobalt.stalker.MediaLibrary

/** What plays before and after something in the list it belongs to; null where there is nothing. */
data class Neighbours(val previous: MediaItem? = null, val next: MediaItem? = null) {
    val none: Boolean get() = previous == null && next == null
}

/**
 * Which episode comes before and after the one playing: the season's list as
 * the portal orders it, or an album's tracks. A film in a category has no
 * neighbours, and neither has one of an episode's several files, which are the
 * same episode over again.
 *
 * It stops at the season's ends: the last episode of a season has no next.
 */
class EpisodeOrder(
    private val library: MediaLibrary,
    /** How many pages of a season are read looking for the episode before giving up. */
    private val maxPages: Int = 30,
) {
    /**
     * The neighbours of [item]. [shown] is the list it was picked from, if
     * there is one, and [shownComplete] whether that list has loaded to its
     * end: where it is the episode's own season and settles the answer, the
     * portal is not asked. Otherwise the
     * list [item] came from is read a page at a time until the episode after
     * it turns up. A failure to read is no neighbour on that side.
     */
    suspend fun around(item: MediaItem, shown: List<MediaItem> = emptyList(), shownComplete: Boolean = false): Neighbours {
        if (!inRun(item)) return Neighbours()
        // Only the list the episode itself came from says what is either side of it.
        val own = shown.isNotEmpty() && shown.all { it.parent == item.parent }
        val fromShown = if (own) among(shown, item) else null
        if (fromShown != null && (fromShown.next != null || shownComplete)) return fromShown
        if (!listed(item)) return fromShown ?: Neighbours()

        val seen = LinkedHashMap<String, MediaItem>()
        for (page in 1..maxPages) {
            val result = library.items(item.parent, page).getOrNull() ?: break
            val before = seen.size
            result.items.forEach { seen.putIfAbsent(it.id, it) }
            among(seen.values.toList(), item)?.let { if (it.next != null) return it }
            val total = result.total
            if (result.items.isEmpty() || seen.size == before || (total != null && seen.size >= total)) break
        }
        return among(seen.values.toList(), item) ?: fromShown ?: Neighbours()
    }

    companion object {
        /** Whether [item] is one of a run that plays in order: an episode, or a track of an album. */
        fun inRun(item: MediaItem): Boolean {
            if (!item.playable || item.parent.episodeId != null) return false
            return item.kind == MediaKind.EPISODE || listed(item)
        }

        /** Whether the list [item] came from is a season's, a series' or an album's, which the portal can be asked for. */
        private fun listed(item: MediaItem): Boolean =
            item.parent.episodeId == null && (item.parent.seasonId != null || item.parent.movieId != null || item.parent.albumId != null)

        /**
         * The playable items either side of [item] in [items]; null if it is
         * not among them. What only opens (a season in a list of episodes)
         * is passed over, and so is anything that came from another list
         * than [item] did: [items] may be what a search found, or what was
         * left part-way, where its neighbours are no episodes of its season.
         */
        fun among(items: List<MediaItem>, item: MediaItem): Neighbours? {
            val playable = items.filter { it.playable && it.parent == item.parent }
            val at = playable.indexOfFirst { it.id == item.id }
            if (at < 0) return null
            return Neighbours(playable.getOrNull(at - 1), playable.getOrNull(at + 1))
        }
    }
}
