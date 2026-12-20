package io.cobalt.stalker

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.io.IOException

/** Discovery over real HTTP: a MockWebServer that answers on one path only. */
class PortalResolverTest {

    private lateinit var server: MockWebServer
    private val resolver = DefaultPortalResolver(OkHttpTransport())

    @BeforeEach
    fun start() {
        server = MockWebServer()
        server.start()
    }

    @AfterEach
    fun stop() = server.shutdown()

    private fun answerOn(path: String) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.requestUrl?.encodedPath == path && request.requestUrl?.queryParameter("action") == "handshake") {
                    MockResponse().setBody(fixture("handshake.json"))
                } else {
                    MockResponse().setResponseCode(404)
                }
        }
    }

    private fun config(url: String, endpoint: String? = null) = PortalConfig(url, Fixtures.identity, endpoint)

    @ParameterizedTest
    @ValueSource(strings = ["/portal.php", "/stalker_portal/server/load.php", "/server/load.php"])
    fun `finds each kind of endpoint`(path: String) = runTest {
        answerOn(path)
        val base = server.url("/c/").toString()
        val resolved = resolver.resolve(config(base)).getOrThrow()
        assertEquals(server.url(path).toString(), resolved.endpoint)
    }

    @Test
    fun `stalker_portal keeps its segment in the base`() = runTest {
        answerOn("/stalker_portal/server/load.php")
        val resolved = resolver.resolve(config(server.url("/stalker_portal/c/").toString())).getOrThrow()
        assertTrue(resolved.base.endsWith("/stalker_portal"), resolved.base)
    }

    @Test
    fun `nothing answering is portal not found`() = runTest {
        answerOn("/nowhere")
        assertEquals(PortalError.PortalNotFound, resolver.resolve(config(server.url("/").toString())).portalError())
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `a remembered endpoint costs no request`() = runTest {
        val portal = FakePortal()
        val result = DefaultPortalResolver(portal).resolve(config("http://h/c/", "http://h/portal.php")).getOrThrow()
        assertEquals(ResolvedPortal("http://h", "http://h/portal.php"), result)
        assertTrue(portal.seen.isEmpty())
    }

    @Test
    fun `no network at all is a network error`() = runTest {
        val down = HttpClient { _, _ -> throw IOException("unreachable") }
        assertTrue(DefaultPortalResolver(down).resolve(config("http://h")).portalError() is PortalError.Network)
    }

    @Test
    fun `an unusable url is portal not found`() = runTest {
        assertEquals(PortalError.PortalNotFound, DefaultPortalResolver(FakePortal()).resolve(config("ftp://x")).portalError())
    }
}
