package io.cobalt.tv.save

import io.cobalt.transfers.Kind
import io.cobalt.transfers.Origin
import io.cobalt.transfers.State
import io.cobalt.transfers.TransferJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SizesTest {
    @Test
    fun `sizes read as a person says them`() {
        assertEquals("512 B", Sizes.bytes(512))
        assertEquals("12 KB", Sizes.bytes(12 * 1024))
        assertEquals("1.5 MB", Sizes.bytes(1_572_864))
        assertEquals("730 MB", Sizes.bytes(730L shl 20))
        assertEquals("1.4 GB", Sizes.bytes(1_503_238_553))
        assertEquals("3.2 MB/s", Sizes.speed(3_355_443))
    }

    @Test
    fun `lengths of time`() {
        assertEquals("45 min", Sizes.minutes(45))
        assertEquals("1 h", Sizes.minutes(60))
        assertEquals("2 h 30 min", Sizes.minutes(150))
        assertEquals("under a minute", Sizes.left(40_000))
        assertEquals("12 min", Sizes.left(11 * 60_000 + 1))
        assertEquals("1 h 5 min", Sizes.left(65 * 60_000))
    }

    @Test
    fun `a share's address is taken however it was typed`() {
        assertEquals("http://192.168.1.20:8123/dav/", ShareUrl.normalize(" 192.168.1.20:8123/dav "))
        assertEquals("https://sand.lan/sub/Films/", ShareUrl.normalize("https://sand.lan/sub/Films/"))
        assertEquals("http://sand.lan/dav/", ShareUrl.normalize("http://sand.lan/dav//?x=1#y"))
        assertNull(ShareUrl.normalize(""))
        assertNull(ShareUrl.normalize("ftp://sand.lan/dav/"))
        assertNull(ShareUrl.normalize("not an address"))
        assertNull(SaveTo("", "pw").share)
        assertEquals("http://sand.lan/dav/", SaveTo("sand.lan/dav", "pw").share?.folder)
    }

    private fun job(state: State, kind: Kind = Kind.FILE, sent: Long = 0, total: Long? = null, speed: Long = 0, endsAt: Long? = null, error: String? = null) =
        TransferJob(
            id = "j", kind = kind, title = "The Long Harbour", folder = "Video club", profileId = "p",
            origin = if (kind == Kind.FILE) Origin.Media("VOD", "11", "The Long Harbour", "film11", "PLAYABLE") else Origin.Live("101", 101, "News", "cmd"),
            path = listOf("Video club", "The Long Harbour (2019).mp4"),
            state = state, sent = sent, total = total, bytesPerSecond = speed, error = error, createdAt = 0, endsAt = endsAt,
        )

    @Test
    fun `how a transfer is going, in a line`() {
        val running = job(State.RUNNING, sent = 420L shl 20, total = 1_503_238_553, speed = 3_250_586)
        assertEquals("420 MB of 1.4 GB · 3.1 MB/s · 6 min left", TransferText.progress(running, 0))
        assertEquals(0.29f, TransferText.fraction(running)!!, 0.01f)
        // On the Downloads screen the speed stands on its own, beside the title.
        assertEquals("420 MB of 1.4 GB · 6 min left", TransferText.progress(running, 0, withSpeed = false))
        assertEquals("3.1 MB/s", TransferText.speed(running))
        assertNull(TransferText.speed(job(State.RUNNING, sent = 1)))
        assertNull(TransferText.speed(job(State.STORING, sent = 1, speed = 5)))

        assertEquals("12 MB", TransferText.progress(job(State.RUNNING, sent = 12L shl 20), 0))
        assertNull(TransferText.fraction(job(State.RUNNING, sent = 12L shl 20)))
        assertEquals("Waiting", TransferText.progress(job(State.QUEUED), 0))
        assertEquals("Waiting · 12 MB saved so far", TransferText.progress(job(State.QUEUED, sent = 12L shl 20), 0))
        assertEquals("Being stored on SAND · 1.4 GB", TransferText.progress(job(State.STORING, sent = 1_503_238_553), 0))
        assertEquals("Saved · 1.4 GB", TransferText.progress(job(State.DONE, sent = 1_503_238_553), 0))
        assertEquals("Already on SAND · 1.4 GB", TransferText.progress(job(State.DONE, sent = 1_503_238_553).copy(skipped = true), 0))
        assertEquals("SAND did not answer", TransferText.progress(job(State.FAILED, error = "SAND did not answer"), 0))

        val recording = job(State.RUNNING, kind = Kind.LIVE, sent = 90L shl 20, speed = 500_000, endsAt = 60 * 60_000L)
        assertEquals("90 MB · 488 KB/s · 45 min left", TransferText.progress(recording, 15 * 60_000L))
        assertEquals(0.25f, TransferText.fraction(recording, 15 * 60_000L)!!, 0.001f)
        assertEquals("Cancelled", TransferText.progress(job(State.CANCELLED, kind = Kind.LIVE, sent = 90L shl 20), 0))
    }

    @Test
    fun `the notification says what is under way and what is waiting`() {
        val film = job(State.RUNNING, sent = 50L shl 20, total = 100L shl 20, speed = 1L shl 20)
        val waiting = job(State.QUEUED).copy(id = "w")
        val notice = TransferNotice.of(listOf(film, waiting, job(State.DONE).copy(id = "d")), 0)
        assertEquals("Saving The Long Harbour", notice.title)
        assertEquals("50 MB of 100 MB · 1.0 MB/s · under a minute left · 1 waiting", notice.text)
        assertEquals(50, notice.percent)

        val recording = TransferNotice.of(listOf(job(State.RUNNING, kind = Kind.LIVE, sent = 1 shl 20, endsAt = 600_000)), 300_000)
        assertEquals("Recording The Long Harbour", recording.title)
        assertTrue(recording.recording)
        assertEquals(50, recording.percent)

        assertEquals("Saving to SAND", TransferNotice.of(emptyList(), 0).title)
    }
}
