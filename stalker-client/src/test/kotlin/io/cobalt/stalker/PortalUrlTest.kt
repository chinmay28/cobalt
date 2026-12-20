package io.cobalt.stalker

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

class PortalUrlTest {

    @ParameterizedTest
    @CsvSource(
        "http://host:8080/c/, http://host:8080",
        "http://host:8080/c, http://host:8080",
        "host.example, http://host.example",
        "host.example:88/, http://host.example:88",
        "http://host/stalker_portal/c/, http://host/stalker_portal",
        "HTTPS://Host.example/c/?x=1#top, https://Host.example",
        "  http://host//c//  , http://host",
        "http://host/portal.php, http://host/portal.php",
    )
    fun `normalizes to a base`(raw: String, base: String) {
        assertEquals(base, PortalUrl.normalize(raw))
    }

    @ParameterizedTest
    @CsvSource("''", "ftp://host/c/", "http://", "'http://bad host/'")
    fun `refuses what cannot be a portal`(raw: String) {
        assertNull(PortalUrl.normalize(raw))
    }

    @Test
    fun `candidates are tried in the documented order`() {
        assertEquals(
            listOf("http://h/portal.php", "http://h/stalker_portal/server/load.php", "http://h/server/load.php"),
            PortalUrl.candidates("http://h"),
        )
    }

    @Test
    fun `a pasted endpoint is tried first`() {
        assertEquals("http://h/stalker_portal/server/load.php", PortalUrl.candidates("http://h/stalker_portal/server/load.php").first())
    }

    @Test
    fun `base of an endpoint`() {
        assertEquals("http://h:1", PortalUrl.baseOf("http://h:1/portal.php"))
        assertEquals("http://h/stalker_portal", PortalUrl.baseOf("http://h/stalker_portal/server/load.php"))
    }

    @Test
    fun cleartext() {
        assertTrue(PortalUrl.isCleartext("http://h"))
        assertFalse(PortalUrl.isCleartext("https://h"))
    }
}
