package io.cobalt.stalker

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class MagRequestTest {

    private val identity = Fixtures.identity.copy(model = "MAG254", timezone = "America/Los_Angeles")

    @Test
    fun `headers say MAG and carry the cookie`() {
        val h = MagRequest.headers(identity, "http://h:8080", token = null)
        assertEquals(MagRequest.USER_AGENT, h["User-Agent"])
        assertEquals("Model: MAG254; Link: WiFi", h["X-User-Agent"])
        assertEquals("mac=00%3A1A%3A79%3A00%3A00%3A01; stb_lang=en; timezone=America%2FLos_Angeles", h["Cookie"])
        assertEquals("http://h:8080/c/", h["Referer"])
        assertFalse("Authorization" in h)
    }

    @Test
    fun `bearer after the handshake`() {
        assertEquals("Bearer T", MagRequest.headers(identity, "http://h", "T")["Authorization"])
    }

    @Test
    fun `stream headers never carry the token`() {
        assertEquals(setOf("User-Agent", "Cookie"), MagRequest.streamHeaders(identity).keys)
    }

    @Test
    fun `query values are encoded`() {
        val url = MagRequest.url("http://h/portal.php", listOf("cmd" to "ffmpeg http://x/a?b=c&d", "type" to "itv"))
        assertEquals("http://h/portal.php?cmd=ffmpeg%20http%3A%2F%2Fx%2Fa%3Fb%3Dc%26d&type=itv&JsHttpRequest=1-xml", url)
        assertEquals("ffmpeg http://x/a?b=c&d", queryOf(url)["cmd"])
    }
}
