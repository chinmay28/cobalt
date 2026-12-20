package io.cobalt.stalker

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class MacAddressTest {

    @ParameterizedTest
    @ValueSource(strings = ["00:1A:79:12:34:5F", "00:1a:79:12:34:5f", "00-1A-79-12-34-5F", "001A7912345F", " 00 1a 79 12 34 5f ", "001A.7912.345F"])
    fun `accepts the shapes people type`(raw: String) {
        assertEquals("00:1A:79:12:34:5F", MacAddress.parse(raw)?.value)
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "00:1A:79:12:34", "00:1A:79:12:34:56:78", "00:1A:79:12:34:5G", "00:1A:79/12:34:56", "mac"])
    fun `rejects anything but six octets`(raw: String) {
        assertNull(MacAddress.parse(raw))
    }
}
