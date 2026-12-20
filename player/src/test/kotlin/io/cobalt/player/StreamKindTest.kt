package io.cobalt.player

import org.junit.Assert.assertEquals
import org.junit.Test

class StreamKindTest {
    @Test
    fun kinds() {
        assertEquals(StreamKind.HLS, StreamKind.of("http://h/live/1/index.m3u8?token=x"))
        assertEquals(StreamKind.HLS, StreamKind.of("http://h/LIVE.M3U8"))
        assertEquals(StreamKind.HLS, StreamKind.of("http://h/play/live.php?stream=1&extension=m3u8"))
        assertEquals(StreamKind.PROGRESSIVE, StreamKind.of("http://h/play/live.php?stream=1&extension=ts"))
        assertEquals(StreamKind.PROGRESSIVE, StreamKind.of("http://h/ch/101_"))
        assertEquals(StreamKind.PROGRESSIVE, StreamKind.of("http://h/a.ts#x.m3u8"))
    }
}
