package io.cobalt.stalker

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.IOException

class DiagnosticsTest {

    private var now = 1_000L
    private val log = DiagnosticsLog(capacity = 3, clock = { now })

    @Test
    fun `an exchange keeps the request, the answer and how long it took`() = runTest {
        val http = RecordingHttpClient(
            { _, _ -> now += 250; HttpResponse(200, """{"js":{"token":"T"}}""") },
            log,
            clock = { now },
        )
        val url = "http://h/portal.php?type=stb&action=handshake&token=&JsHttpRequest=1-xml"
        http.get(url, mapOf("Cookie" to "mac=00%3A1A%3A79%3A00%3A00%3A01"))

        val e = log.entries().single() as DiagnosticsLog.Exchange
        assertEquals(1_000L, e.atMillis)
        assertEquals(250L, e.durationMillis)
        assertEquals(200, e.code)
        assertEquals("""{"js":{"token":"T"}}""", e.body)
        assertNull(e.failure)
        assertEquals("handshake", e.action)
        assertEquals("", e.query["token"])
        assertEquals("http://h/portal.php", e.path)
        assertEquals("mac=00%3A1A%3A79%3A00%3A00%3A01", e.headers["Cookie"])
    }

    @Test
    fun `a request with no answer is kept with why, and still fails`() = runTest {
        val http = RecordingHttpClient({ _, _ -> throw IOException("timeout") }, log, clock = { now })
        assertThrows<IOException> { http.get("http://h/x", emptyMap()) }

        val e = log.entries().single() as DiagnosticsLog.Exchange
        assertNull(e.code)
        assertNull(e.body)
        assertEquals("IOException: timeout", e.failure)
    }

    @Test
    fun `the bearer token is shortened, nothing else`() {
        log.exchange("http://h/x", mapOf("Authorization" to "Bearer 0123456789ABCDEF", "Cookie" to "mac=1"), now, HttpResponse(200, ""), null)
        val e = log.entries().single() as DiagnosticsLog.Exchange
        assertEquals("Bearer 012345…(16 chars)", e.headers["Authorization"])
        assertEquals("mac=1", e.headers["Cookie"])
    }

    @Test
    fun `a long body is cut, with its whole length kept`() {
        val body = "x".repeat(DiagnosticsLog.MAX_BODY + 10)
        log.exchange("http://h/x", emptyMap(), now, HttpResponse(200, body), null)
        val e = log.entries().single() as DiagnosticsLog.Exchange
        assertEquals(DiagnosticsLog.MAX_BODY + 1, e.body!!.length)
        assertTrue(e.body!!.endsWith("…"))
        assertEquals(body.length, e.bodyLength)
    }

    @Test
    fun `only the newest entries are kept`() {
        (1..5).forEach { log.note("n$it") }
        assertEquals(listOf("n3", "n4", "n5"), log.entries().map { (it as DiagnosticsLog.Note).text })
    }

    @Test
    fun `listeners hear of every change until removed`() {
        var calls = 0
        val listener = { calls++; Unit }
        log.addListener(listener)
        log.note("a")
        log.clear()
        log.removeListener(listener)
        log.note("b")
        assertEquals(2, calls)
        assertEquals(1, log.entries().size)
    }

    @Test
    fun `the query is decoded`() {
        val q = DiagnosticsLog.queryOf("http://h/x?a=1&ver=A%20B%3B&empty=&flag")
        assertEquals(mapOf("a" to "1", "ver" to "A B;", "empty" to "", "flag" to ""), q)
        assertEquals(emptyMap<String, String>(), DiagnosticsLog.queryOf("http://h/x"))
    }
}
