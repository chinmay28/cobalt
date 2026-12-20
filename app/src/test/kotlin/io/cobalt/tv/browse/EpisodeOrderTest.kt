package io.cobalt.tv.browse

import io.cobalt.stalker.MediaCategory
import io.cobalt.stalker.MediaItem
import io.cobalt.stalker.MediaKind
import io.cobalt.stalker.MediaLibrary
import io.cobalt.stalker.MediaPage
import io.cobalt.stalker.MediaQuery
import io.cobalt.stalker.MediaSection
import io.cobalt.stalker.PortalError
import io.cobalt.stalker.PortalException
import io.cobalt.stalker.Stream
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EpisodeOrderTest {

    private val season = MediaQuery(MediaSection.SERIES, categoryId = "3", movieId = "90", seasonId = "90:1")
    private fun episode(n: Int) = MediaItem(MediaSection.SERIES, "e$n", "Episode $n", "ep$n", MediaKind.EPISODE, season)
    private val film = MediaItem(MediaSection.VOD, "f", "Film", "cmd", MediaKind.PLAYABLE, MediaQuery(MediaSection.VOD, categoryId = "7"))

    /** A season of [count] episodes, [pageSize] to a page. */
    private class Seasons(val count: Int, val pageSize: Int, val episode: (Int) -> MediaItem) : MediaLibrary {
        val asked = mutableListOf<Int>()
        var failFrom = Int.MAX_VALUE

        override suspend fun categories(section: MediaSection) = Result.success(emptyList<MediaCategory>())

        override suspend fun items(query: MediaQuery, page: Int): Result<MediaPage> {
            asked += page
            if (page >= failFrom) return Result.failure(PortalException(PortalError.Http(500)))
            val all = (1..count).map(episode)
            return Result.success(MediaPage(all.drop((page - 1) * pageSize).take(pageSize), count, pageSize))
        }

        override suspend fun mediaStream(item: MediaItem) = Result.success(Stream("http://x", emptyMap()))
        override suspend fun accountInfo() = Result.success(emptyList<Pair<String, String>>())
    }

    @Test
    fun `an episode is in a run, a film and an episode's files are not`() {
        assertTrue(EpisodeOrder.inRun(episode(1)))
        assertFalse(EpisodeOrder.inRun(film))
        val file = MediaItem(MediaSection.SERIES, "file", "720p", "cmd", MediaKind.PLAYABLE, season.copy(episodeId = "e1"))
        assertFalse(EpisodeOrder.inRun(file))
        val track = MediaItem(MediaSection.AUDIO_CLUB, "t", "Track", "cmd", MediaKind.PLAYABLE, MediaQuery(MediaSection.AUDIO_CLUB, albumId = "4"))
        assertTrue(EpisodeOrder.inRun(track))
        // Something that only opens is not played, so has no place in a run.
        assertFalse(EpisodeOrder.inRun(episode(1).copy(cmd = null)))
    }

    @Test
    fun `among a list, the playable ones either side`() {
        val list = listOf(episode(1), episode(2).copy(cmd = null), episode(3), episode(4))
        assertEquals(Neighbours(episode(1), episode(4)), EpisodeOrder.among(list, episode(3)))
        assertEquals(Neighbours(null, episode(3)), EpisodeOrder.among(list, episode(1)))
        assertEquals(Neighbours(episode(3), null), EpisodeOrder.among(list, episode(4)))
        assertNull(EpisodeOrder.among(list, episode(9)))
    }

    @Test
    fun `a list of other things is no guide to an episode's neighbours`() = runTest {
        // What was left part-way: a film, the episode, an episode of another season.
        val other = episode(7).copy(id = "s2e7", parent = season.copy(seasonId = "90:2"))
        val mixed = listOf(film, episode(2), other)
        assertEquals(Neighbours(), EpisodeOrder.among(mixed, episode(2)))
        // So the season is asked for, though the list on show was whole.
        val lib = Seasons(4, 14, ::episode)
        assertEquals(Neighbours(episode(1), episode(3)), EpisodeOrder(lib).around(episode(2), mixed, shownComplete = true))
        assertEquals(listOf(1), lib.asked)
    }

    @Test
    fun `the list on show answers without asking the portal`() = runTest {
        val lib = Seasons(4, 14, ::episode)
        val shown = (1..4).map(::episode)
        assertEquals(Neighbours(episode(1), episode(3)), EpisodeOrder(lib).around(episode(2), shown))
        // The last of a list that is all there: the season's last.
        assertEquals(Neighbours(episode(3), null), EpisodeOrder(lib).around(episode(4), shown, shownComplete = true))
        assertTrue(lib.asked.isEmpty())
    }

    @Test
    fun `the last of a list still loading asks the portal for what follows`() = runTest {
        val lib = Seasons(6, 3, ::episode)
        val shown = (1..3).map(::episode)
        assertEquals(Neighbours(episode(2), episode(4)), EpisodeOrder(lib).around(episode(3), shown))
        assertEquals(listOf(1, 2), lib.asked)
    }

    @Test
    fun `with no list on show, the season is read until the next one turns up`() = runTest {
        val lib = Seasons(9, 3, ::episode)
        assertEquals(Neighbours(episode(4), episode(6)), EpisodeOrder(lib).around(episode(5)))
        assertEquals(listOf(1, 2), lib.asked)
        // The season's last: read to its end, and no next.
        assertEquals(Neighbours(episode(8), null), EpisodeOrder(lib).around(episode(9)))
    }

    @Test
    fun `a film has no neighbours and the portal is not asked`() = runTest {
        val lib = Seasons(3, 3, ::episode)
        assertTrue(EpisodeOrder(lib).around(film, listOf(film, film.copy(id = "g"))).none)
        assertTrue(lib.asked.isEmpty())
    }

    @Test
    fun `numbered episodes of an older portal go by the list on show only`() = runTest {
        val series = MediaItem(MediaSection.VOD, "90", "Harbour Lights", "cmd", MediaKind.SERIES, MediaQuery(MediaSection.VOD, categoryId = "7"), episodes = listOf(1, 2, 3))
        val numbered = series.episodeItems()
        val lib = Seasons(3, 3, ::episode)
        assertEquals(Neighbours(numbered[0], numbered[2]), EpisodeOrder(lib).around(numbered[1], numbered, shownComplete = true))
        // Without the list (picked up from what was left part-way) there is no telling.
        assertTrue(EpisodeOrder(lib).around(numbered[1]).none)
        assertTrue(lib.asked.isEmpty())
    }

    @Test
    fun `a failure to read is no neighbour, not an error`() = runTest {
        val lib = Seasons(9, 3, ::episode).apply { failFrom = 2 }
        assertEquals(Neighbours(episode(2), null), EpisodeOrder(lib).around(episode(3)))
        lib.failFrom = 1
        assertTrue(EpisodeOrder(lib).around(episode(3)).none)
    }

    @Test
    fun `reading stops after so many pages`() = runTest {
        val lib = Seasons(100, 1, ::episode)
        assertNull(EpisodeOrder(lib, maxPages = 5).around(episode(50)).next)
        assertEquals(5, lib.asked.size)
    }
}
