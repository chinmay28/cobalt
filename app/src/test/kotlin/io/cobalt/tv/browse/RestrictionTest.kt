package io.cobalt.tv.browse

import io.cobalt.stalker.Catchup
import io.cobalt.stalker.Channel
import io.cobalt.stalker.Genre
import io.cobalt.stalker.MediaCategory
import io.cobalt.stalker.MediaItem
import io.cobalt.stalker.MediaKind
import io.cobalt.stalker.MediaLibrary
import io.cobalt.stalker.MediaPage
import io.cobalt.stalker.MediaQuery
import io.cobalt.stalker.MediaSection
import io.cobalt.stalker.PortalError
import io.cobalt.stalker.PortalException
import io.cobalt.stalker.Programme
import io.cobalt.stalker.Stream
import io.cobalt.vps.Played
import io.cobalt.vps.Scope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rules of server/internal/api's restrict.go and narrowed.go, as their tests have them. */
class RestrictionTest {
    private val genres = listOf(Genre("*", "All"), Genre("1", "News"), Genre("4", "Kids"))
    private val channels = listOf(Channel("a", 1, "News 24", "c", genreId = "1"), Channel("b", 2, "Cartoon Coast", "c", genreId = "4"), Channel("c", 3, "Loose", "c"))
    private val kids = Scope(true, listOf("4"))

    @Test
    fun `live TV is the genres a rule names, and All is what they hold`() {
        assertEquals(listOf("*", "4"), Restriction.genres(kids, genres).map { it.id })
        assertEquals(listOf("Cartoon Coast"), Restriction.channels(kids, channels).map { it.name })
        assertEquals(genres, Restriction.genres(Scope.OPEN, genres))
        assertEquals(channels, Restriction.channels(Scope.OPEN, channels))
        assertEquals(listOf("*"), Restriction.genres(Scope(true, emptyList()), genres).map { it.id })
        assertTrue(Restriction.channels(Scope(true, emptyList()), channels).isEmpty())
    }

    @Test
    fun `what was played, as the VPS is told of it`() {
        assertEquals(Played("channel", "Cartoon Coast", category = "Kids"), Restriction.played(channels[1], genres, "ignored"))
        assertEquals(Played("channel", "Loose"), Restriction.played(channels[2], genres, ""))
        val film = MediaItem(MediaSection.VOD, "1", "Northbound", "cmd", MediaKind.PLAYABLE, MediaQuery(MediaSection.VOD))
        assertEquals(Played("film", "Northbound"), Restriction.played(film, genres, ""))
        val episode = film.copy(section = MediaSection.SERIES, name = "Episode 3")
        assertEquals(Played("episode", "Episode 3", under = "Harbour Lights · Season 1"), Restriction.played(episode, genres, "Harbour Lights · Season 1"))
        assertEquals("radio", Restriction.played(film.copy(section = MediaSection.RADIO), genres, "").kind)
        val programme = Catchup(channels[0], Programme("The Late Report", 0, 1, id = "p"))
        assertEquals(Played("catchup", "The Late Report", under = "News 24"), Restriction.played(programme, genres, ""))
    }

    @Test
    fun `the same thing opened again is one watching`() {
        val replays = Replays()
        val film = Played("film", "Northbound")
        val minute = 60_000L
        assertFalse(replays.again(film, 0))
        assertTrue(replays.again(film, minute))
        // Each opening counts from the one before it.
        assertTrue(replays.again(film, 5 * minute))
        assertFalse(replays.again(film, 11 * minute))
        assertFalse(replays.again(Played("film", "Salt and Iron"), 12 * minute))
        assertFalse(replays.again(film, 13 * minute))
    }

    /** Categories 5 (five films), 6 (two) and 7 (four), three to a page; [says] whether the portal gives totals. */
    private class Portal(val says: Boolean = true) : MediaLibrary {
        val sizes = mapOf("5" to 5, "6" to 2, "7" to 4)
        val asked = mutableListOf<String>()
        var broken = setOf<String>()

        override suspend fun categories(section: MediaSection) =
            Result.success(listOf(MediaCategory("*", "All"), MediaCategory("5", "Drama"), MediaCategory("6", "Comedy"), MediaCategory("7", "Horror")))

        override suspend fun items(query: MediaQuery, page: Int): Result<MediaPage> {
            asked += "${query.categoryId}/$page" + (query.search?.let { "?$it" } ?: "") + (query.movieId?.let { "#$it" } ?: "")
            if (query.categoryId in broken) return Result.failure(PortalException(PortalError.Http(500)))
            val all = if (query.categoryId == "*") sizes.flatMap { (c, n) -> (1..n).map { "$c-$it" } } else (1..sizes.getValue(query.categoryId)).map { "${query.categoryId}-$it" }
            val matching = all.filter { query.search == null || it.endsWith(query.search!!) }
            val items = matching.drop((page - 1) * 3).take(3).map { MediaItem(query.section, it.takeIf { query.search == null } ?: it.substringAfter('-'), "Film $it", "cmd", MediaKind.PLAYABLE, query) }
            return Result.success(MediaPage(items, matching.size.takeIf { says }, 3))
        }

        override suspend fun mediaStream(item: MediaItem) = Result.success(Stream("http://x", emptyMap()))
        override suspend fun accountInfo() = Result.success(emptyList<Pair<String, String>>())
    }

    private val vod = MediaQuery(MediaSection.VOD)
    private fun narrowed(portal: Portal, vararg ids: String) = NarrowedLibrary(portal, { if (it == MediaSection.VOD) Scope(true, ids.toList()) else Scope.OPEN })

    @Test
    fun `a section with no rule is as the portal has it`() = runTest {
        val portal = Portal()
        val library = NarrowedLibrary(portal, { Scope.OPEN })
        assertEquals(4, library.categories(MediaSection.VOD).getOrThrow().size)
        assertEquals(11, library.items(vod, 1).getOrThrow().total)
        assertEquals(listOf("*/1"), portal.asked)
    }

    @Test
    fun `a narrowed section lists its categories, and nothing of the others`() = runTest {
        val portal = Portal()
        val library = narrowed(portal, "5", "7")
        assertEquals(listOf("*", "5", "7"), library.categories(MediaSection.VOD).getOrThrow().map { it.id })
        assertEquals(4, library.categories(MediaSection.SERIES).getOrThrow().size)
        assertEquals(listOf("5-1", "5-2", "5-3"), library.items(vod.copy(categoryId = "5"), 1).getOrThrow().items.map { it.id })
        val other = library.items(vod.copy(categoryId = "6"), 1).getOrThrow()
        assertTrue(other.items.isEmpty())
        assertEquals(0, other.total)
        assertEquals(listOf("5/1"), portal.asked)
        // What a title holds is the portal's to say.
        library.items(vod.copy(categoryId = "6", movieId = "9"), 1)
        assertEquals("6/1#9", portal.asked.last())
    }

    @Test
    fun `All of a narrowed section is its categories laid end to end`() = runTest {
        val portal = Portal()
        val library = narrowed(portal, "5", "7")
        val pages = (1..5).map { library.items(vod, it).getOrThrow() }
        assertEquals(listOf(listOf("5-1", "5-2", "5-3"), listOf("5-4", "5-5"), listOf("7-1", "7-2", "7-3"), listOf("7-4"), emptyList()), pages.map { p -> p.items.map { it.id } })
        // Until the last category is measured there is known to be more; from then on, how much.
        assertEquals(listOf(6, 6, 9, 9, 9), pages.map { it.total })
        assertTrue("the whole section is never asked for", portal.asked.none { it.startsWith("*") })
        // How long each is, is remembered: a page deep in is asked for alone.
        portal.asked.clear()
        library.items(vod, 4)
        assertEquals(listOf("7/2"), portal.asked)
    }

    @Test
    fun `a portal that will not say how long a list is has its pages counted, once`() = runTest {
        val portal = Portal(says = false)
        val library = narrowed(portal, "5", "7")
        assertEquals(listOf("7-1", "7-2", "7-3"), library.items(vod, 3).getOrThrow().items.map { it.id })
        assertEquals(9, library.items(vod, 4).getOrThrow().total)
        portal.asked.clear()
        library.items(vod, 2)
        assertEquals(listOf("5/2"), portal.asked)
    }

    @Test
    fun `how long a list is, is asked again after a quarter of an hour`() = runTest {
        var now = 0L
        val portal = Portal()
        val library = NarrowedLibrary(portal, { Scope(true, listOf("5")) }, { now })
        library.items(vod, 2)
        assertEquals(listOf("5/1", "5/2"), portal.asked)
        now = 16 * 60_000L
        library.items(vod, 2)
        assertEquals(listOf("5/1", "5/2", "5/1", "5/2"), portal.asked)
    }

    @Test
    fun `a search of All looks in each category, and has a title once`() = runTest {
        val portal = Portal()
        val library = narrowed(portal, "5", "7")
        val found = library.items(vod.copy(search = "2"), 1).getOrThrow()
        assertEquals(listOf("5/1?2", "7/1?2"), portal.asked)
        assertEquals(listOf("2"), found.items.map { it.id })
        assertEquals(1, found.total)
        assertTrue(library.items(vod.copy(search = "2"), 2).getOrThrow().items.isEmpty())
        // Within one category the portal is asked as it stands.
        library.items(vod.copy(categoryId = "7", search = "2"), 1)
        assertEquals("7/1?2", portal.asked.last())
        // One category failing is passed over; all of them failing is a failure.
        portal.broken = setOf("5")
        assertEquals(1, library.items(vod.copy(search = "1"), 1).getOrThrow().items.size)
        portal.broken = setOf("5", "7")
        assertTrue(library.items(vod.copy(search = "1"), 1).isFailure)
    }

    @Test
    fun `a failure to list is a failure`() = runTest {
        val portal = Portal().apply { broken = setOf("5") }
        assertTrue(narrowed(portal, "5", "7").items(vod, 1).isFailure)
    }
}
