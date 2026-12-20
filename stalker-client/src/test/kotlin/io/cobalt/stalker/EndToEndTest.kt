package io.cobalt.stalker

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The whole path over OkHttp: discovery, login, a channel, its link. */
class EndToEndTest {

    @Test
    fun `from a pasted url to a playable link`() = runBlocking {
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val url = request.requestUrl!!
                    if (url.encodedPath != "/stalker_portal/server/load.php") return MockResponse().setResponseCode(404)
                    val name = when (url.queryParameter("action")) {
                        "handshake" -> "handshake.json"
                        "get_profile" -> "profile_ok.json"
                        "get_all_channels" -> "all_channels.json"
                        "create_link" -> "create_link.json"
                        else -> return MockResponse().setResponseCode(400)
                    }
                    return MockResponse().setBody(fixture(name))
                }
            }
            server.start()
            val portal = StalkerPortal(PortalConfig(server.url("/stalker_portal/c/").toString(), Fixtures.identity), OkHttpTransport())
            val account = portal.open().getOrThrow()
            assertEquals(server.url("/stalker_portal/server/load.php").toString(), account.endpoint)
            val first = portal.channels().getOrThrow().first()
            assertEquals("Example News", first.name)
            val stream = portal.streamUrl(first).getOrThrow()
            assertEquals("http://stream.example.invalid/live/play/abc.ts?token=SECRET", stream.url)

            // The cookie and the MAG identity reached the wire.
            var last: RecordedRequest? = null
            repeat(server.requestCount) { last = server.takeRequest() }
            assertEquals("mac=00%3A1A%3A79%3A00%3A00%3A01; stb_lang=en; timezone=Europe%2FLondon", last!!.getHeader("Cookie"))
            assertEquals("Model: MAG250; Link: WiFi", last!!.getHeader("X-User-Agent"))
        }
    }
}
