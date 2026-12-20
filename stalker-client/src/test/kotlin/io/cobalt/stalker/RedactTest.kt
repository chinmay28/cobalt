package io.cobalt.stalker

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class RedactTest {
    @Test
    fun `masks macs, tokens and queries`() {
        assertEquals(
            "mac 00:… sent Bearer … to http://h/x?…",
            Redact.text("mac 00:1A:79:00:00:01 sent Bearer abc123 to http://h/x?token=s"),
        )
        assertEquals("mac=00:…;", Redact.text("mac=00%3A1A%3A79%3A00%3A00%3A01;"))
        assertEquals("http://h/a.ts?…", Redact.url("http://h/a.ts?token=1"))
        assertEquals("http://h/a.ts", Redact.url("http://h/a.ts"))
    }
}
