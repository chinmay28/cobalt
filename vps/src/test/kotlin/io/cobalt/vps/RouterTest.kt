package io.cobalt.vps

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList

class RouterTest {
    private val server = MockWebServer().apply { repeat(9) { enqueue(MockResponse().setBody("hello")) } }
    private val asked = CopyOnWriteArrayList<String>()
    private val router = Router()
    private val client = router.route(OkHttpClient())

    /** Opens everything at the server, whatever was asked for. */
    private val there = Dialer { host, port ->
        asked += "$host:$port"
        val s = Socket("127.0.0.1", server.port)
        object : Far {
            override val input = s.getInputStream()
            override val output = s.getOutputStream()
            override fun close() = s.close()
        }
    }

    @AfterEach fun stop() = server.shutdown()

    private fun get(url: String) = client.newCall(Request.Builder().url(url).build()).execute().use { it.body!!.string() }

    @Test
    fun `the way out is straight until told otherwise`() {
        get("http://portal.example.com:${server.port}/")
        assertEquals(1, router.ways().direct)
        router.through(there)
        // The name goes as it is, and is one nobody could have looked up.
        repeat(2) { assertEquals("hello", get("http://nowhere.invalid:81/")) }
        assertEquals(listOf("nowhere.invalid:81"), asked)
        val ways = router.ways()
        assertEquals(listOf(true, 0, 1), listOf(ways.viaVps, ways.direct, ways.vps))
        assertEquals("nowhere.invalid", ways.recent.single().host)
    }

    @Test
    fun `a connection kept open from before is not used`() {
        get("http://portal.example.com:${server.port}/")
        router.through(there)
        get("http://portal.example.com:${server.port}/")
        assertEquals(listOf(0, 1), router.ways().run { listOf(direct, vps) })
    }

    @Test
    fun `nothing goes straight when the other way fails`() {
        router.through { _, _ -> throw IOException("the tunnel is down") }
        assertThrows(IOException::class.java) { get("http://portal.example.com:${server.port}/") }
        assertEquals(0, server.requestCount)
        assertEquals(0, router.ways().direct)
        assertEquals("the tunnel is down", router.ways().recent.last().failure)
    }

    @Test
    fun `a connection being opened when it changes fails`() {
        router.through { host, port -> there.dial(host, port).also { router.through(null) } }
        assertThrows(IOException::class.java) { get("http://1.2.3.4/") }
    }

    @Test
    fun `what is at home is opened from here`() {
        router.through { _, _ -> throw IOException("down") }
        assertEquals("hello", get("http://127.0.0.1:${server.port}/"))
        assertEquals(1, router.ways().home)
    }

    @Test
    fun `at home`() {
        val home = listOf("127.0.0.1", "::1", "[::1]", "192.168.1.9", "10.0.0.1", "172.20.0.1", "100.100.1.2", "169.254.1.1", "fe80::1%eth0", "fd00::1", "localhost", "sand", "sand.local", "Pi.LAN.", "0.0.0.0")
        val away = listOf("185.246.209.231", "8.8.8.8", "172.32.0.1", "2606:4700::1", "portal.example.com", "local.example.com", "x.notlocal", "10.example.com")
        assertEquals(home, home.filter(Router::atHome))
        assertEquals(emptyList<String>(), away.filter(Router::atHome))
    }
}
