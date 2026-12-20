package io.cobalt.transfers

import io.cobalt.stalker.Stream
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException

private const val MIB = 1L shl 20
private const val GIB = 1L shl 30

class PartSizeTest {
    @Test
    fun `before any measure a part is four megabytes`() {
        assertEquals(4 * MIB, PartSize.choose(null, null, 64 * MIB).toLong())
        assertEquals(4 * MIB, PartSize.choose(10 * GIB / 4, 0, 64 * MIB).toLong())
    }

    @Test
    fun `a part is about eight seconds of the link`() {
        assertEquals(4_000_000, PartSize.choose(null, 500_000, 64 * MIB))
        assertEquals(12_000_000, PartSize.choose(GIB, 1_500_000, 64 * MIB))
    }

    @Test
    fun `a part is never under a megabyte or over sixteen`() {
        assertEquals(MIB, PartSize.choose(null, 10_000, 64 * MIB).toLong())
        assertEquals(16 * MIB, PartSize.choose(null, 100 * MIB, 64 * MIB).toLong())
    }

    @Test
    fun `a large file is not cut into more than two thousand parts, while the limit allows`() {
        // 20 GiB over a slow link: 8 s would be 800 kB and 26 000 parts.
        val size = PartSize.choose(20 * GIB, 100_000, 64 * MIB).toLong()
        assertEquals((20 * GIB + 1999) / 2000, size)
        assertTrue(20 * GIB / size <= 2000)
        assertEquals(16 * MIB, PartSize.choose(100 * GIB, 100_000, 64 * MIB).toLong())
    }

    @Test
    fun `a part is never more than the share takes or the file holds`() {
        assertEquals(2 * MIB, PartSize.choose(null, 100 * MIB, 2 * MIB).toLong())
        assertEquals(4096, PartSize.choose(null, null, 4096))
        assertEquals(300_000, PartSize.choose(300_000, null, 64 * MIB))
        assertEquals(1, PartSize.choose(1, 5_000_000, 64 * MIB))
    }
}

class MeterTest {
    private var at = 0L
    private val meter = Meter { at }

    /** [millis] of bytes arriving at [bytesPerSecond], a tenth of a second at a time. */
    private fun flow(millis: Long, bytesPerSecond: Long, count: (Int) -> Unit) {
        repeat((millis / 100).toInt()) {
            at += 100
            count((bytesPerSecond / 10).toInt())
        }
    }

    private fun assertNear(want: Long, got: Long, within: Double = 0.05) {
        assertTrue(got in (want * (1 - within)).toLong()..(want * (1 + within)).toLong()) { "$got is not near $want" }
    }

    @Test
    fun `before anything moves there is no speed`() {
        assertEquals(0, meter.rate())
        meter.reading()
        at += 5_000
        assertEquals(0, meter.rate())
    }

    @Test
    fun `while only reading has been seen, the speed is the reading speed`() {
        meter.reading()
        flow(200, 1_000_000, meter::read)
        // Early, and already about right.
        assertNear(1_000_000, meter.rate())
        flow(3_000, 1_000_000, meter::read)
        assertNear(1_000_000, meter.rate())
    }

    @Test
    fun `end to end is what reading and sending allow between them, and holds from turn to turn`() {
        // Parts read at 1 MB/s and sent at 4 MB/s go at 0.8 MB/s.
        val seen = ArrayList<Long>()
        repeat(4) {
            meter.reading()
            flow(2_000, 1_000_000, meter::read)
            if (it > 0) seen += meter.rate()
            meter.sending()
            flow(500, 4_000_000, meter::sent)
            seen += meter.rate()
            meter.idle()
        }
        seen.forEach { assertNear(800_000, it) }
    }

    @Test
    fun `a change of speed shows within a few seconds`() {
        meter.reading()
        flow(3_000, 1_000_000, meter::read)
        flow(4_000, 250_000, meter::read)
        assertNear(250_000, meter.rate(), within = 0.1)
    }

    @Test
    fun `a stall shows as one, and time spent on neither turn does not`() {
        meter.reading()
        flow(3_000, 1_000_000, meter::read)
        meter.idle()
        at += 60_000
        assertNear(1_000_000, meter.rate())

        meter.reading()
        at += 5_000
        assertTrue(meter.rate() < 50_000) { "${meter.rate()}" }
    }
}

class StoreTest {
    private val jobs = listOf(
        TransferJob(
            id = "a", kind = Kind.FILE, title = "A film", folder = "Video club", profileId = "p",
            origin = Origin.Media("vod", "12", "A film", "cmd", "movie", episode = 3),
            path = listOf("Video club", "A film.mkv"), state = State.RUNNING, sent = 1234, total = 99999,
            cursor = "4:12", bytesPerSecond = 77, createdAt = 1,
        ),
        TransferJob(
            id = "b", kind = Kind.LIVE, title = "News", folder = "Recordings", profileId = "p",
            origin = Origin.Live("7", 7, "News", "ffmpeg http://x/7"), path = listOf("Recordings", "News.ts"),
            state = State.FAILED, error = "The recording time has passed", createdAt = 2, endsAt = 5000, finishedAt = 6000,
        ),
    )

    @Test
    fun `what is saved is what is loaded`(@TempDir dir: File) {
        val file = File(dir, "deep/transfers.json")
        FileTransferStore(file).save(jobs)
        assertEquals(jobs, FileTransferStore(file).load())
        FileTransferStore(file).save(jobs.take(1))
        assertEquals(jobs.take(1), FileTransferStore(file).load())
        assertEquals(listOf("transfers.json"), file.parentFile.list()!!.toList())
    }

    @Test
    fun `no file, or one that will not read, is no jobs`(@TempDir dir: File) {
        val file = File(dir, "transfers.json")
        assertEquals(emptyList<TransferJob>(), FileTransferStore(file).load())
        file.writeText("""[{"id":"a","kind":"FILE","ti""")
        assertEquals(emptyList<TransferJob>(), FileTransferStore(file).load())
        file.writeText("not json at all")
        assertEquals(emptyList<TransferJob>(), FileTransferStore(file).load())
        // And it can be written over.
        FileTransferStore(file).save(jobs)
        assertEquals(jobs, FileTransferStore(file).load())
    }

    @Test
    fun `a field a later version adds does not lose the list`(@TempDir dir: File) {
        val file = File(dir, "transfers.json")
        FileTransferStore(file).save(jobs.take(1))
        file.writeText(file.readText().replaceFirst("{", """{"someday":true,"""))
        assertEquals(jobs.take(1), FileTransferStore(file).load())
    }

    @Test
    fun `a job is active until it ends`() {
        val job = jobs[0]
        assertTrue(job.copy(state = State.QUEUED).active)
        assertTrue(job.copy(state = State.RUNNING).active)
        assertTrue(job.copy(state = State.STORING).active)
        assertFalse(job.copy(state = State.DONE).active)
        assertFalse(job.copy(state = State.FAILED).active)
        assertFalse(job.copy(state = State.CANCELLED).active)
        assertEquals(jobs, MemoryTransferStore(jobs).load())
    }
}

class PlaylistTest {
    @Test
    fun `a master playlist lists variants, and the best has the most bits`() {
        val master = Playlist.parse(
            """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360
            low/index.m3u8
            #EXT-X-STREAM-INF:CODECS="avc1.4d401f,mp4a.40.2",BANDWIDTH=2800000
            http://cdn.example/high/index.m3u8?k=1
            #EXT-X-STREAM-INF:AVERAGE-BANDWIDTH=9900000,BANDWIDTH=1400000
            mid/index.m3u8
            """.trimIndent(),
            "http://portal.example/play/film.m3u8?token=1",
        ) as Playlist.Master
        assertEquals(
            listOf(
                Playlist.Variant("http://portal.example/play/low/index.m3u8", 800000),
                Playlist.Variant("http://cdn.example/high/index.m3u8?k=1", 2800000),
                Playlist.Variant("http://portal.example/play/mid/index.m3u8", 1400000),
            ),
            master.variants,
        )
        assertEquals(2800000, master.best!!.bandwidth)
    }

    @Test
    fun `a media playlist lists segments by sequence`() {
        val media = Playlist.parse(
            """
            #EXTM3U
            #EXT-X-VERSION:6
            #EXT-X-TARGETDURATION:4
            #EXT-X-MEDIA-SEQUENCE:120
            #EXT-X-KEY:METHOD=NONE
            #EXT-X-MAP:URI="init.mp4"
            #EXTINF:4.0,
            seg120.m4s
            #EXTINF:3.5,
            /abs/seg121.m4s
            """.trimIndent(),
            "http://portal.example/live/7/index.m3u8",
        ) as Playlist.Media
        assertEquals(
            listOf(
                Playlist.Segment("http://portal.example/live/7/seg120.m4s", 120),
                Playlist.Segment("http://portal.example/abs/seg121.m4s", 121),
            ),
            media.segments,
        )
        assertEquals("http://portal.example/live/7/init.mp4", media.init)
        assertEquals(4.0, media.targetSeconds)
        assertFalse(media.ended)
        assertFalse(media.encrypted)
        assertFalse(media.ranged)
    }

    @Test
    fun `the end, a key and byte ranges are noticed`() {
        val media = Playlist.parse(
            "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"key\"\n#EXTINF:4,\n#EXT-X-BYTERANGE:100@0\na.ts\n#EXT-X-ENDLIST\n",
            "http://x/y.m3u8",
        ) as Playlist.Media
        assertTrue(media.ended)
        assertTrue(media.encrypted)
        assertTrue(media.ranged)
        assertEquals(0, media.segments.single().sequence)
    }

    @Test
    fun `what does not begin as a playlist is not one`() {
        assertNull(Playlist.parse("<html>Not found</html>", "http://x/y.m3u8"))
        assertNull(Playlist.parse("", "http://x/y.m3u8"))
    }
}

class SourceProbeTest {
    private val origin = Portal()
    private val probe = SourceProbe(OkHttpClient())

    @org.junit.jupiter.api.AfterEach
    fun stop() = origin.close()

    @Test
    fun `a file says how long it is and what it is`() = runBlocking {
        origin.file("/films/night.mkv", ByteArray(5000), type = "application/octet-stream")
        assertEquals(Probed(5000, hls = false, extension = "mkv"), probe.probe(origin.link("/films/night.mkv")))
        // The portal's headers go with the request.
        assertEquals("yes", origin.server.takeRequest().getHeader("X-Portal"))
    }

    @Test
    fun `with no name to go by the type says what it is`() = runBlocking {
        origin.file("/play/1234", ByteArray(700), type = "video/mp4; charset=binary")
        assertEquals(Probed(700, hls = false, extension = "mp4"), probe.probe(origin.link("/play/1234")))
        origin.file("/play/5678", ByteArray(700), type = "application/octet-stream")
        assertEquals(Probed(700, hls = false, extension = null), probe.probe(origin.link("/play/5678")))
    }

    @Test
    fun `a stream with no length has none`() = runBlocking {
        origin.file("/live/7.ts", ByteArray(100_000), type = "video/mp2t", length = false)
        assertEquals(Probed(null, hls = false, extension = "ts"), probe.probe(origin.link("/live/7.ts")))
    }

    @Test
    fun `a playlist is known by its type, its name or its first line`() = runBlocking {
        val want = Probed(null, hls = true, extension = "ts")
        origin.text("/a", "#EXTM3U\n")
        assertEquals(want, probe.probe(origin.link("/a")))
        origin.text("/b/index.m3u8", "#EXTM3U\n", type = "text/plain")
        assertEquals(want, probe.probe(origin.link("/b/index.m3u8")))
        origin.text("/c", "#EXTM3U\n#EXT-X-ENDLIST\n", type = "application/octet-stream")
        assertEquals(want, probe.probe(origin.link("/c")))
    }

    @Test
    fun `a refusal, or no server, throws`() {
        assertThrows<IOException> { runBlocking { probe.probe(origin.link("/nothing")) } }
        origin.route("/gone") { MockResponse().setResponseCode(403) }
        assertThrows<IOException> { runBlocking { probe.probe(origin.link("/gone")) } }
        assertThrows<IOException> { runBlocking { probe.probe(Stream("not a link", emptyMap())) } }
    }
}
