package io.cobalt.tv

import androidx.test.core.app.ApplicationProvider
import io.cobalt.player.PlayerController
import io.cobalt.player.StreamSource
import io.cobalt.stalker.MediaItem
import io.cobalt.stalker.MediaKind
import io.cobalt.stalker.MediaQuery
import io.cobalt.stalker.MediaSection
import io.cobalt.stalker.Stream
import io.cobalt.vps.Router
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Two films, one after the other, from a provider laid out as real ones are:
 * the link is a dispatcher's, which sends the player on to another server,
 * whose playlist names a playlist, which names segments. All that is asked
 * for the second film must be the second film's.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TwoFilmsTest {
    private val asked = CopyOnWriteArrayList<String>()

    private fun server(answer: (String) -> MockResponse) = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                asked += request.path!!
                return answer(request.path!!)
            }
        }
    }

    private val edge = server { path ->
        when {
            path.endsWith("index.m3u8") -> MockResponse().setBody("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000\ntracks/mono.m3u8\n")
            path.endsWith("mono.m3u8") -> MockResponse().setBody("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:4\n#EXTINF:4,\nseg-1.ts\n#EXTINF:4,\nseg-2.ts\n#EXT-X-ENDLIST\n")
            else -> MockResponse().setBody("x".repeat(188 * 20))
        }
    }
    private val dispatcher = server { path -> MockResponse().setResponseCode(302).setHeader("Location", edge.url("/edge$path").toString()) }

    private fun film(id: String) = MediaItem(id = id, section = MediaSection.VOD, name = id, kind = MediaKind.PLAYABLE, cmd = "/media/$id.mpg", parent = MediaQuery(MediaSection.VOD))

    private fun until(what: String, yes: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!yes()) {
            check(System.currentTimeMillis() < end) { "never: $what; asked $asked" }
            shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50))
            Thread.sleep(20)
        }
    }

    @Test
    fun `the second film is fetched, and not the first again`() {
        val player = PlayerController(
            ApplicationProvider.getApplicationContext(),
            source = StreamSource { Result.success(Stream(dispatcher.url("/${it.id}/index.m3u8").toString(), mapOf("Cookie" to "mac=1"))) },
            scope = CoroutineScope(Dispatchers.Main.immediate),
            http = Router().route(OkHttpClient()),
        )
        for (id in listOf("first", "second", "third")) {
            asked.clear()
            player.play(film(id))
            until("a segment of $id") { asked.any { it.endsWith(".ts") } }
            println("ASKED $id: $asked")
            assertTrue("$asked", asked.all { "/$id/" in it })
            assertEquals("/$id/index.m3u8", asked.first())
            player.stopPlayback()
            until("$id has stopped") { player.item == null }
        }
        player.release()
        edge.shutdown()
        dispatcher.shutdown()
    }
}
