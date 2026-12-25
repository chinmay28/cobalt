package io.cobalt.tv.save

import io.cobalt.stalker.DeviceIdentity
import io.cobalt.stalker.HttpClient
import io.cobalt.stalker.HttpResponse
import io.cobalt.stalker.MacAddress
import io.cobalt.stalker.MediaItem
import io.cobalt.stalker.MediaKind
import io.cobalt.stalker.MediaQuery
import io.cobalt.stalker.MediaSection
import io.cobalt.stalker.PortalConfig
import io.cobalt.stalker.StalkerPortal
import io.cobalt.transfers.Origin
import io.cobalt.transfers.Probed
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A season saved whole from a portal that lists each episode with files of
 * its own, and yet chooses what to send by the series number: every file
 * must be asked for by its episode's number, when it is measured and again
 * when it is saved, or the same episode is saved under every name.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SeriesByNumberTest {
    /** create_link as it was asked: the file, and the number with it. */
    private val links = CopyOnWriteArrayList<Pair<String?, String?>>()

    private val http = HttpClient { url, _ ->
        val q = url.toHttpUrl()
        val episode = q.queryParameter("episode_id")
        val js = when (q.queryParameter("action")) {
            "handshake" -> """{"token":"T"}"""
            "get_profile" -> """{"id":"1","status":0}"""
            "create_link" -> {
                links += q.queryParameter("cmd") to q.queryParameter("series")
                """{"id":851024,"cmd":"http://stream/${q.queryParameter("series")}/index.m3u8"}"""
            }
            else -> if (episode != null && episode != "0") {
                """{"total_items":"1","max_page_items":14,"data":[{"id":"f$episode","series_id":"$episode","name":"Hindi / 1080","is_file":true,"cmd":"/media/file_$episode.mpg"}]}"""
            } else {
                """{"total_items":"3","max_page_items":14,"data":[
                    {"id":"13","series_number":"3","series":["3","2","1"],"name":"Episode 3","is_episode":true},
                    {"id":"12","series_number":"2","series":["3","2","1"],"name":"Episode 2","is_episode":true},
                    {"id":"11","series_number":"1","series":["3","2","1"],"name":"Episode 1","is_episode":true}]}"""
            }
        }
        HttpResponse(200, """{"js":$js}""")
    }

    @Test
    fun `each episode of a season is asked for by its number, measured and saved`() = runTest {
        val portal = StalkerPortal(
            PortalConfig("http://h/stalker_portal/c/", DeviceIdentity(MacAddress.parse("00:1A:79:00:00:01")!!, timezone = "UTC"), "http://h/stalker_portal/server/load.php"),
            http,
        )
        portal.open().getOrThrow()
        val season = MediaItem(MediaSection.VOD, "444101", "Season 1", null, MediaKind.SEASON, MediaQuery(MediaSection.VOD, movieId = "851024"))
        val planner = DownloadPlanner({ Probed(null, hls = true, extension = null) }, this)
        planner.start(portal, PlanTarget.Item(season, listOf("Show")), MediaSection.VOD)
        advanceUntilIdle()

        val wanted = setOf("/media/file_13.mpg" to "3", "/media/file_12.mpg" to "2", "/media/file_11.mpg" to "1")
        assertEquals("measured", wanted, links.toSet())

        val jobs = planner.plan.value!!.jobs("p", 0) { "id" }
        assertEquals(listOf("Episode 3", "Episode 2", "Episode 1"), jobs.map { it.title })
        // What a transfer asks for, once the job has been kept and read back.
        links.clear()
        jobs.forEach { portal.mediaStream((it.origin as Origin.Media).toItem()).getOrThrow() }
        assertEquals("saved", wanted.toList(), links.toList())
    }
}
