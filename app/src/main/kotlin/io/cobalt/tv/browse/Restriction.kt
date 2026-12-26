package io.cobalt.tv.browse

import io.cobalt.stalker.Catchup
import io.cobalt.stalker.Channel
import io.cobalt.stalker.Genre
import io.cobalt.stalker.MediaCategory
import io.cobalt.stalker.MediaItem
import io.cobalt.stalker.MediaLibrary
import io.cobalt.stalker.MediaPage
import io.cobalt.stalker.MediaQuery
import io.cobalt.stalker.MediaSection
import io.cobalt.stalker.Playable
import io.cobalt.vps.Played
import io.cobalt.vps.Scope

/**
 * What the policy this device is under, as a client of a VPS, does to what
 * it lists and finds, and what it tells the VPS of what was played. Playing
 * itself is never refused: a policy is about lists and searches. The rules
 * are the web app's (server/internal/api/restrict.go).
 */
object Restriction {

    /** The genres [scope] names, and the one that holds everything, which then holds what they hold. */
    fun genres(scope: Scope, genres: List<Genre>): List<Genre> =
        if (!scope.narrowed) genres else genres.filter { it.id == Genre.ALL || scope.has(it.id) }

    /** The channels of the genres [scope] names. */
    fun channels(scope: Scope, channels: List<Channel>): List<Channel> =
        if (!scope.narrowed) channels else channels.filter { scope.has(it.genreId) }

    /** The categories [scope] names, and the one that holds everything. */
    fun categories(scope: Scope, categories: List<MediaCategory>): List<MediaCategory> =
        if (!scope.narrowed) categories else categories.filter { it.id == MediaCategory.ALL || scope.has(it.id) }

    /**
     * [item] as the VPS is told of it: a channel with its genre's name, a
     * film or an episode with what it belongs to ([under]), a programme from
     * the archive with its channel. Where and when are added by whoever
     * sends it.
     */
    fun played(item: Playable, genres: List<Genre>, under: String): Played = when (item) {
        is Channel -> Played("channel", item.name, category = genres.firstOrNull { it.id == item.genreId && it.id != Genre.ALL }?.title.orEmpty())
        is Catchup -> Played("catchup", item.programme.title, under = item.channel.name)
        is MediaItem -> Played(
            when (item.section) {
                MediaSection.VOD -> "film"
                MediaSection.SERIES -> "episode"
                else -> item.section.type
            },
            item.title, under = under,
        )
    }
}

/**
 * What was played last, so that the same thing opened again within
 * [REPLAY_FOR] of the last time is one watching: a stream that stalls is
 * opened afresh, and is not watched twice for it. Each opening counts from
 * the one before.
 */
class Replays {
    private var what: Played? = null
    private var at = 0L

    /** Whether [played] is what was played last, within [REPLAY_FOR] of [now]; and notes it as played at [now] either way. */
    @Synchronized
    fun again(played: Played, now: Long): Boolean {
        val same = what == played && now - at < REPLAY_FOR
        what = played
        at = now
        return same
    }

    companion object {
        const val REPLAY_FOR = 5 * 60_000L
    }
}

/**
 * [inner] as a policy leaves it: [scope] says what is left of a section,
 * each time it is asked.
 *
 * - What a title holds (seasons, episodes, files, tracks) is as the portal
 *   has it: only a category's own list and a search are narrowed.
 * - A category the scope does not name lists nothing.
 * - The whole of a narrowed section is the categories it does name, one
 *   after another: the portal is never asked for the whole section, which
 *   would hold what the policy leaves out. A page of it is one page of one
 *   category, and its total is one more than have been listed while there
 *   are categories not yet measured, so that whoever is paging asks on.
 * - A search of the whole is the first page of each category's answer, a
 *   title once, and fails only when every category did.
 */
class NarrowedLibrary(
    private val inner: MediaLibrary,
    private val scope: (MediaSection) -> Scope,
    private val now: () -> Long = System::currentTimeMillis,
) : MediaLibrary by inner {

    private class Length(val pages: Int, val items: Int, val size: Int, val at: Long)

    private val held = HashMap<Pair<MediaSection, String>, Length>()

    override suspend fun categories(section: MediaSection): Result<List<MediaCategory>> =
        inner.categories(section).map { Restriction.categories(scope(section), it) }

    override suspend fun items(query: MediaQuery, page: Int): Result<MediaPage> {
        val scope = scope(query.section)
        val inside = query.movieId != null || query.seasonId != null || query.episodeId != null || query.albumId != null
        val category = query.categoryId
        if (!scope.narrowed || inside || (category != MediaCategory.ALL && scope.has(category))) return inner.items(query, page)
        if (category != MediaCategory.ALL) return Result.success(MediaPage(emptyList(), 0, null))
        val fetch: suspend (String, Int) -> Result<MediaPage> = { within, at -> inner.items(query.copy(categoryId = within), at) }
        return if (query.search.isNullOrEmpty()) page(query.section, scope.ids, fetch, page) else found(scope.ids, fetch, page)
    }

    private fun known(section: MediaSection, category: String): Length? =
        synchronized(held) { held[section to category] }?.takeIf { now() - it.at < LENGTHS_FOR }

    /** How long [category]'s list is, and its first page if that had to be fetched to find out. */
    private suspend fun measure(section: MediaSection, category: String, fetch: suspend (String, Int) -> Result<MediaPage>): Result<Pair<Length, MediaPage?>> {
        known(section, category)?.let { return Result.success(it to null) }
        val first = fetch(category, 1).getOrElse { return Result.failure(it) }
        val total = first.total
        val size = first.pageSize ?: 0
        var pages = 0
        var items = 0
        when {
            first.items.isEmpty() -> Unit
            total != null && size > 0 -> {
                items = total
                pages = (total + size - 1) / size
            }
            total != null || size == 0 -> {
                items = first.items.size
                pages = 1
            }
            else -> {
                // The portal will not say: the pages are counted, once.
                items = first.items.size
                pages = 1
                var last = first.items.size
                while (last >= size && pages < WALKED) {
                    last = fetch(category, pages + 1).getOrElse { return Result.failure(it) }.items.size
                    if (last == 0) break
                    pages++
                    items += last
                }
            }
        }
        val length = Length(pages, items, size, now())
        synchronized(held) { held[section to category] = length }
        return Result.success(length to first)
    }

    private suspend fun page(section: MediaSection, categories: List<String>, fetch: suspend (String, Int) -> Result<MediaPage>, page: Int): Result<MediaPage> {
        var at = page
        var before = 0
        for ((i, category) in categories.withIndex()) {
            val (length, first) = measure(section, category, fetch).getOrElse { return Result.failure(it) }
            if (at > length.pages) {
                at -= length.pages
                before += length.items
                continue
            }
            val got = if (at == 1 && first != null) first else fetch(category, at).getOrElse { return Result.failure(it) }
            var total = before + length.items
            for (later in categories.drop(i + 1)) {
                val known = synchronized(held) { held[section to later] }
                if (known == null) {
                    // Not known to be the end: at least what this page reaches, and one.
                    total = maxOf(total, before + (at - 1) * length.size + got.items.size) + 1
                    break
                }
                total += known.items
            }
            return Result.success(MediaPage(got.items, total, got.pageSize))
        }
        return Result.success(MediaPage(emptyList(), before, null))
    }

    private suspend fun found(categories: List<String>, fetch: suspend (String, Int) -> Result<MediaPage>, page: Int): Result<MediaPage> {
        if (page > 1) return Result.success(MediaPage(emptyList(), 0, null))
        val seen = HashSet<String>()
        val items = ArrayList<MediaItem>()
        var failure: Throwable? = null
        var worked = false
        for (category in categories.take(SEARCHED_AT_ONCE)) {
            val got = fetch(category, 1).getOrElse {
                failure = it
                null
            } ?: continue
            worked = true
            got.items.filterTo(items) { seen.add(it.id) }
        }
        failure?.let { if (!worked) return Result.failure(it) }
        return Result.success(MediaPage(items, items.size, items.size))
    }

    private companion object {
        /** How long a category's length is taken to hold. */
        const val LENGTHS_FOR = 15 * 60_000L

        /** The most pages of a category that are counted when the portal will not say how many there are. */
        const val WALKED = 100

        /** The most categories one search is put to. */
        const val SEARCHED_AT_ONCE = 40
    }
}
