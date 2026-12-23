package io.cobalt.stalker

import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Against a stream server that answers everything on a connection with what was asked on it first. */
class ForOneTitleTest {
    private val connections = AtomicInteger()
    private val server = ServerSocket(0).also { s ->
        thread(isDaemon = true) {
            while (true) {
                val c = runCatching { s.accept() }.getOrNull() ?: break
                connections.incrementAndGet()
                thread(isDaemon = true) {
                    val lines = c.getInputStream().bufferedReader()
                    var film: String? = null
                    while (true) {
                        val asked = lines.readLine()?.split(' ')?.getOrNull(1) ?: break
                        while (!lines.readLine().isNullOrEmpty()) Unit
                        val answer = film ?: asked.also { film = it }
                        c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${answer.length}\r\n\r\n$answer".toByteArray())
                    }
                }
            }
        }
    }

    @AfterEach fun stop() = server.close()

    private fun OkHttpClient.get(film: String) =
        newCall(Request.Builder().url("http://127.0.0.1:${server.localPort}$film").build()).execute().use { it.body!!.string() }

    @Test
    fun `each title is what was asked for`() {
        val http = OkHttpClient()
        // What this is against: one client for both plays the first twice.
        assertEquals(listOf("/a", "/a"), listOf(http.get("/a"), http.get("/b")))
        assertEquals(listOf("/a", "/b", "/c"), listOf("/a", "/b", "/c").map { http.forOneTitle().get(it) })
    }

    @Test
    fun `within a title connections are kept`() {
        val title = OkHttpClient().forOneTitle()
        repeat(3) { title.get("/a") }
        assertEquals(1, connections.get())
    }
}
