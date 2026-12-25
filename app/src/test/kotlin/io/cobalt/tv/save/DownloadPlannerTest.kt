package io.cobalt.tv.save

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
import io.cobalt.transfers.Kind
import io.cobalt.transfers.Origin
import io.cobalt.transfers.Probed
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DownloadPlannerTest {

    /**
     * A video club: [films] films, three a page, then a series (id 9) of two
     * seasons of three episodes; a series (id 8) an older portal numbers; and
     * an episode (id 7) that holds two files of itself.
     */
    private class FakeLibrary(val films: Int = 4) : MediaLibrary {
        var failPage: Int? = null
        val linked = mutableListOf<String>()

        override suspend fun categories(section: MediaSection) = Result.success(listOf(MediaCategory("*", "All")))

        override suspend fun items(query: MediaQuery, page: Int): Result<MediaPage> {
            if (page == failPage) return Result.failure(PortalException(PortalError.Http(500)))
            val items = when {
                query.episodeId != null -> if (page > 1) emptyList() else listOf("HD", "SD").map {
                    MediaItem(query.section, "${query.episodeId}-$it", it, "cmd-$it", MediaKind.PLAYABLE, query)
                }
                query.seasonId != null -> if (page > 1) emptyList() else (1..3).map {
                    MediaItem(query.section, "${query.seasonId}-e$it", "Episode $it", "ep$it", MediaKind.EPISODE, query)
                }
                query.movieId != null -> if (page > 1) emptyList() else (1..2).map {
                    MediaItem(query.section, "${query.movieId}:$it", "Season $it", null, MediaKind.SEASON, query)
                }
                else -> {
                    val all = (1..films).map {
                        MediaItem(query.section, "f$it", "Film $it", "film$it", MediaKind.PLAYABLE, query, year = "20%02d".format(it % 100))
                    } + MediaItem(query.section, "9", "Harbour Lights", null, MediaKind.SERIES, query)
                    all.drop((page - 1) * 3).take(3)
                }
            }
            return Result.success(MediaPage(items, total = null, pageSize = 3))
        }

        override suspend fun mediaStream(item: MediaItem): Result<Stream> {
            linked += item.id
            return if (item.id == "f2") Result.failure(PortalException(PortalError.NoStream("nothing_to_play")))
            else Result.success(Stream("http://stream/${item.id}", emptyMap()))
        }

        override suspend fun accountInfo() = Result.success(emptyList<Pair<String, String>>())
    }

    /** Films are 1000 bytes times their number; episodes say nothing of their length. */
    private val probe: suspend (Stream) -> Probed? = { stream ->
        val id = stream.url.substringAfterLast('/')
        when {
            id.startsWith("f") -> Probed(id.drop(1).toLong() * 1000, hls = false, extension = "mkv")
            else -> Probed(null, hls = true, extension = null)
        }
    }

    private val vod = MediaQuery(MediaSection.VOD)
    private fun TestScope.planner() = DownloadPlanner(probe, this)

    @Test
    fun `one film is one file, sized`() = runTest {
        val planner = planner()
        val film = MediaItem(MediaSection.VOD, "f3", "Film 3", "film3", MediaKind.PLAYABLE, vod, year = "2003")
        planner.start(FakeLibrary(), PlanTarget.Item(film), MediaSection.VOD)
        assertTrue(planner.plan.value!!.listing)
        advanceUntilIdle()

        val plan = planner.plan.value!!
        assertEquals("Film 3", plan.title)
        assertTrue(plan.ready)
        assertFalse(plan.measuring)
        assertEquals(1, plan.files.size)
        assertEquals(3000, plan.bytes)
        assertEquals(0, plan.unknown)

        val job = plan.jobs("p1", now = 77) { "id" }.single()
        assertEquals(Kind.FILE, job.kind)
        assertEquals(listOf("Video club", "Film 3 (2003).mkv"), job.path)
        assertEquals(3000L, job.total)
        // What the share already has is skipped, unless the plan is queued to replace it.
        assertFalse(job.replace)
        assertTrue(plan.jobs("p1", now = 77, replace = true) { "id" }.all { it.replace })
        assertEquals("p1", job.profileId)
        assertEquals(77, job.createdAt)
        assertEquals(Origin.Media("VOD", "f3", "Film 3", "film3", "PLAYABLE"), job.origin)
    }

    @Test
    fun `a whole category is every page of it, and what its series hold`() = runTest {
        val library = FakeLibrary(films = 4)
        val planner = planner()
        planner.start(library, PlanTarget.Listing("Drama", vod, under = emptyList()), MediaSection.VOD)
        advanceUntilIdle()

        val plan = planner.plan.value!!
        // Four films over two pages, and two seasons of three episodes.
        assertEquals(10, plan.files.size)
        assertEquals(10, plan.sized)
        // Film 2 has no link, so no size; nor have the episodes, which are streams.
        assertEquals(1000L + 3000 + 4000, plan.bytes)
        assertEquals(7, plan.unknown)
        assertFalse(plan.truncated)

        val paths = plan.jobs("p", 0) { "id" }.map { it.path.joinToString("/") }
        assertEquals("Video club/Film 1 (2001).mkv", paths[0])
        // No link said what Film 2 is: it is taken to be what the section holds.
        assertEquals("Video club/Film 2 (2002).mp4", paths[1])
        assertTrue("Video club/Harbour Lights/Season 1/Episode 1.mp4" in paths)
        assertTrue("Video club/Harbour Lights/Season 2/Episode 3.mp4" in paths)
        assertEquals(paths.size, paths.toSet().size)
        assertEquals("Video club › Harbour Lights › Season 2", plan.jobs("p", 0) { "id" }.last().folder)
    }

    @Test
    fun `a series opened from its list goes under what was opened to reach it`() = runTest {
        val planner = planner()
        val season = MediaItem(MediaSection.SERIES, "9:2", "Season 2", null, MediaKind.SEASON, MediaQuery(MediaSection.SERIES, movieId = "9"))
        // On show: Drama › Harbour Lights. The category is not a folder.
        planner.start(FakeLibrary(), PlanTarget.Item(season, listOf("Harbour Lights")), MediaSection.SERIES)
        advanceUntilIdle()

        val jobs = planner.plan.value!!.jobs("p", 0) { "id" }
        assertEquals(3, jobs.size)
        assertEquals(listOf("Series", "Harbour Lights", "Season 2", "Episode 1.mp4"), jobs.first().path)
    }

    @Test
    fun `numbered episodes and an episode's files`() = runTest {
        val planner = planner()
        val numbered = MediaItem(MediaSection.SERIES, "8", "Old Show", "show8", MediaKind.SERIES, MediaQuery(MediaSection.SERIES), episodes = listOf(1, 2, 3))
        planner.start(FakeLibrary(), PlanTarget.Item(numbered), MediaSection.SERIES)
        advanceUntilIdle()
        val jobs = planner.plan.value!!.jobs("p", 0) { "id" }
        assertEquals(listOf("Series/Old Show/Episode 1.mp4", "Series/Old Show/Episode 2.mp4", "Series/Old Show/Episode 3.mp4"), jobs.map { it.path.joinToString("/") })
        assertEquals(listOf(1, 2, 3), jobs.map { (it.origin as Origin.Media).episode })

        // An episode with no cmd holds the same episode several ways: one is saved, under the episode's name.
        val holder = MediaItem(MediaSection.SERIES, "7", "Episode 7", null, MediaKind.EPISODE, MediaQuery(MediaSection.SERIES, movieId = "9", seasonId = "9:1"))
        planner.start(FakeLibrary(), PlanTarget.Item(holder, listOf("Harbour Lights", "Season 1")), MediaSection.SERIES)
        advanceUntilIdle()
        val file = planner.plan.value!!.jobs("p", 0) { "id" }.single()
        assertEquals(listOf("Series", "Harbour Lights", "Season 1", "Episode 7.mp4"), file.path)
        assertEquals("7-HD", (file.origin as Origin.Media).id)

        // A list already in hand, as the numbered episodes on show are.
        planner.start(FakeLibrary(), PlanTarget.Items("Old Show", numbered.episodeItems().take(2), listOf("Old Show")), MediaSection.SERIES)
        advanceUntilIdle()
        assertEquals(2, planner.plan.value!!.files.size)
    }

    @Test
    fun `numbered episodes with nothing to ask for them through are not queued`() = runTest {
        val planner = planner()
        // No cmd: create_link has nothing to be asked about, whatever the number.
        val bare = MediaItem(MediaSection.VOD, "8", "Season 1", "", MediaKind.SERIES, vod, episodes = listOf(2, 1))
        val library = FakeLibrary()
        planner.start(library, PlanTarget.Item(bare), MediaSection.VOD)
        advanceUntilIdle()
        val plan = planner.plan.value!!
        assertTrue(plan.files.isEmpty())
        assertFalse(plan.ready)
        assertTrue(library.linked.isEmpty())

        // Nor from the list of them on show, where each is a dead end.
        planner.start(library, PlanTarget.Items("Season 1", bare.episodeItems(), listOf("Season 1")), MediaSection.VOD)
        advanceUntilIdle()
        assertTrue(planner.plan.value!!.files.isEmpty())
    }

    @Test
    fun `everything queued can be asked for again`() = runTest {
        val planner = planner()
        planner.start(FakeLibrary(), PlanTarget.Listing("Drama", vod, emptyList()), MediaSection.VOD)
        advanceUntilIdle()
        val jobs = planner.plan.value!!.jobs("p", 0) { "id" }
        assertTrue(jobs.isNotEmpty())
        assertTrue(jobs.all { (it.origin as Origin.Media).toItem().playable })
    }

    @Test
    fun `a folder too large is cut off, and says so`() = runTest {
        val planner = planner()
        planner.start(FakeLibrary(films = DownloadPlanner.MAX_FILES + 40), PlanTarget.Listing("All", vod, emptyList()), MediaSection.VOD)
        advanceUntilIdle()
        val plan = planner.plan.value!!
        assertEquals(DownloadPlanner.MAX_FILES, plan.files.size)
        assertTrue(plan.truncated)
        assertTrue(plan.ready)
    }

    @Test
    fun `a list the portal will not give ends the plan with what was found`() = runTest {
        val library = FakeLibrary().apply { failPage = 2 }
        val planner = planner()
        planner.start(library, PlanTarget.Listing("All", vod, emptyList()), MediaSection.VOD)
        advanceUntilIdle()
        val plan = planner.plan.value!!
        assertEquals(PortalError.Http(500), plan.error)
        assertFalse(plan.listing)
        assertEquals(3, plan.files.size)
        // Nothing was sized: the plan stopped at the error.
        assertTrue(library.linked.isEmpty())
    }

    @Test
    fun `cancelling forgets the plan, and a new one replaces the last`() = runTest {
        val planner = planner()
        planner.start(FakeLibrary(), PlanTarget.Listing("All", vod, emptyList()), MediaSection.VOD)
        planner.cancel()
        advanceUntilIdle()
        assertNull(planner.plan.value)

        planner.start(FakeLibrary(), PlanTarget.Listing("All", vod, emptyList()), MediaSection.VOD)
        planner.start(FakeLibrary(films = 1), PlanTarget.Listing("Few", vod, emptyList()), MediaSection.VOD)
        advanceUntilIdle()
        assertEquals("Few", planner.plan.value!!.title)
        assertEquals(7, planner.plan.value!!.files.size)
    }

    @Test
    fun `radio is live and is never a file`() = runTest {
        val planner = planner()
        val station = MediaItem(MediaSection.RADIO, "r1", "Coast FM", "http://radio/1", MediaKind.PLAYABLE, MediaQuery(MediaSection.RADIO))
        planner.start(FakeLibrary(), PlanTarget.Item(station), MediaSection.RADIO)
        advanceUntilIdle()
        assertTrue(planner.plan.value!!.files.isEmpty())
        assertFalse(planner.plan.value!!.ready)
    }
}
