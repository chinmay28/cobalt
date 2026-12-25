package io.cobalt.transfers

import io.cobalt.webdav.PartAnswer
import io.cobalt.webdav.Share
import io.cobalt.webdav.WebDavClient
import io.cobalt.webdav.fake.FakeShare
import io.cobalt.webdav.fake.FakeShare.Fault
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

private const val KIB = 1024

class TransferManagerTest {
    private val share = FakeShare().apply { maxPartSize = 64L * KIB }
    private val portal = Portal()
    private val http = OkHttpClient()
    private val scopes = ArrayList<CoroutineScope>()
    private val logs = CopyOnWriteArrayList<String>()

    /** A day's patience in a second. */
    private val quick = Timing(
        backoff = { 10 },
        sinkPatience = 3_000,
        livePartPatience = 400,
        storingPoll = 20,
        storeTries = 3,
        liveFlushAfter = 150,
        checkpointEvery = 0,
        sourceFailures = 5,
        restarts = 3,
        reloadShare = 0.05,
        reloadSoonest = 40,
    )

    @AfterEach
    fun stop() {
        scopes.forEach { it.cancel() }
        share.close()
        portal.close()
    }

    private fun here() = Share(share.url("Cobalt"), share.password)

    private fun manager(
        store: TransferStore = MemoryTransferStore(),
        to: () -> Share? = ::here,
        timing: Timing = quick,
        links: LinkSource = portal.links,
    ): TransferManager {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default).also { scopes += it }
        return TransferManager(scope, store, links, to, http, System::currentTimeMillis, { logs += it }, timing).also { it.start() }
    }

    private fun bytes(n: Int, seed: Int = n) = Random(seed).nextBytes(n)

    private fun film(id: String, total: Long? = null, at: Long = 1) = TransferJob(
        id = id, kind = Kind.FILE, title = id, folder = "Video club", profileId = "p",
        origin = Origin.Media("vod", id, id, "cmd", "movie"), path = listOf("Video club", "$id.mkv"),
        total = total, createdAt = at,
    )

    private fun recording(id: String, millis: Long) = TransferJob(
        id = id, kind = Kind.LIVE, title = id, folder = "Recordings", profileId = "p",
        origin = Origin.Live("7", 7, "News", "cmd"), path = listOf("Recordings", "$id.ts"),
        createdAt = 1, endsAt = System.currentTimeMillis() + millis,
    )

    private fun stored(job: TransferJob): ByteArray? = share.file("/Cobalt/" + job.path.joinToString("/"))

    private fun onShare(job: TransferJob) = "/Cobalt/" + job.path.joinToString("/")

    private fun TransferManager.await(id: String, within: Long = 15_000, until: (TransferJob) -> Boolean): TransferJob = runBlocking {
        try {
            withTimeout(within) {
                jobs.first { all -> all.firstOrNull { it.id == id }?.let(until) == true }.first { it.id == id }
            }
        } catch (e: Exception) {
            throw AssertionError("job $id is ${jobs.value.firstOrNull { it.id == id }}\n" + logs.joinToString("\n"), e)
        }
    }

    private fun TransferManager.done(id: String): TransferJob {
        val job = await(id) { !it.active }
        assertEquals(State.DONE, job.state) { "${job.error}\n" + logs.joinToString("\n") }
        return job
    }

    private fun TransferManager.failed(id: String): TransferJob {
        val job = await(id) { !it.active }
        assertEquals(State.FAILED, job.state)
        return job
    }

    private fun eventually(within: Long = 5_000, what: () -> Boolean) {
        val until = System.currentTimeMillis() + within
        while (!what()) {
            if (System.currentTimeMillis() > until) throw AssertionError("still not so\n" + logs.joinToString("\n"))
            Thread.sleep(10)
        }
    }

    // --- a file, in parts ---------------------------------------------------

    @Test
    fun `a file goes in parts and arrives as it was`() {
        val film = bytes(300 * KIB)
        portal.file("/night", film)
        val manager = manager()
        val job = film("night", total = film.size.toLong())
        manager.enqueue(listOf(job))
        assertTrue(manager.active.value)

        val done = manager.done("night")
        assertArrayEquals(film, stored(job))
        assertEquals(film.size.toLong(), done.sent)
        assertEquals(film.size.toLong(), done.total)
        assertNull(done.error)
        eventually { !manager.active.value }
        // 300 KiB through a share that takes 64 KiB at a time.
        assertEquals(listOf(64L, 64, 64, 64, 44).map { it * KIB }, share.partSizes(onShare(job)))
        assertTrue(share.requests().any { it.contentRange == "bytes 0-65535/307200" })
        assertEquals(1, portal.hits("/night").size)
        assertTrue(share.hasFolder("/Cobalt/Video club"))
    }

    @Test
    fun `a file whose length nobody says ends with the question`() {
        val film = bytes(150 * KIB)
        portal.file("/night", film, length = false)
        val manager = manager()
        val job = film("night")
        manager.enqueue(listOf(job))
        val done = manager.done("night")
        assertArrayEquals(film, stored(job))
        assertEquals(film.size.toLong(), done.total)
        assertEquals("bytes */${film.size}", share.requests().last { it.path == onShare(job) }.contentRange)
        assertTrue(share.requests().any { it.contentRange == "bytes 0-65535/*" })
    }

    @Test
    fun `when the portal hangs up mid-file it is asked for the rest, through a new link`() {
        val film = bytes(400 * KIB)
        portal.file("/night", film, cuts = 2)
        val manager = manager()
        val job = film("night", total = film.size.toLong())
        manager.enqueue(listOf(job))
        manager.done("night")
        assertArrayEquals(film, stored(job))

        val hits = portal.hits("/night")
        assertEquals(3, hits.size)
        assertNull(hits[0].range)
        assertTrue(hits.drop(1).all { it.range!!.matches(Regex("bytes=[1-9][0-9]*-")) })
        assertEquals(3, hits.map { it.token }.toSet().size)
    }

    @Test
    fun `a portal that does not do ranges has the front of the file read past`() {
        val film = bytes(200 * KIB)
        portal.file("/night", film, ranges = false, cuts = 1)
        val manager = manager()
        val job = film("night", total = film.size.toLong())
        manager.enqueue(listOf(job))
        manager.done("night")
        assertArrayEquals(film, stored(job))
    }

    @Test
    fun `a part the share did not keep is sent again, and the portal is not asked twice`() {
        val film = bytes(300 * KIB)
        portal.file("/night", film)
        // One discarded, one that never arrived, one that arrived but whose answer was lost.
        share.fail(Fault.DISCARD, Fault.DROP, Fault.LOSE_ANSWER)
        val manager = manager()
        val job = film("night", total = film.size.toLong())
        manager.enqueue(listOf(job))
        manager.done("night")
        assertArrayEquals(film, stored(job))
        assertEquals(1, portal.hits("/night").size)
        // Five parts, two of them sent twice.
        assertEquals(7, share.partSizes(onShare(job)).size)
    }

    @Test
    fun `a new manager carries on from what the share holds`() {
        val film = bytes(640 * KIB)
        portal.file("/night", film, slow = 32L * KIB to 25L)
        val store = MemoryTransferStore()
        val job = film("night", total = film.size.toLong())

        val first = manager(store)
        first.enqueue(listOf(job))
        first.await("night") { it.sent >= 128 * KIB }
        // The process dies.
        runBlocking { scopes.single().coroutineContext.job.cancelAndJoin() }
        val held = share.arrived(onShare(job))!!
        assertTrue(held in 128L * KIB until film.size)
        assertTrue(store.load().single().active)
        val before = portal.seen.size

        val second = manager(store)
        assertEquals(State.RUNNING, second.jobs.value.single().state)
        second.done("night")
        assertArrayEquals(film, stored(job))
        // It asked the portal only for what the share did not have.
        assertEquals("bytes=$held-", portal.seen[before].range)
    }

    @Test
    fun `a share that forgot the file is sent it from the start`() {
        val film = bytes(300 * KIB)
        portal.file("/night", film)
        val job = film("night", total = film.size.toLong()).copy(state = State.RUNNING, sent = 128L * KIB)
        val manager = manager(MemoryTransferStore(listOf(job)))
        manager.done("night")
        assertArrayEquals(film, stored(job))
        assertNull(portal.hits("/night").first().range)
    }

    @Test
    fun `a share that forgets half-way is sent the file from the start`() {
        val film = bytes(640 * KIB)
        portal.file("/night", film, slow = 32L * KIB to 20L)
        val manager = manager()
        val job = film("night", total = film.size.toLong())
        manager.enqueue(listOf(job))
        manager.await("night") { it.sent >= 128 * KIB }
        share.forget()
        manager.done("night")
        assertArrayEquals(film, stored(job))
    }

    @Test
    fun `a file the share already has is done without a byte sent`() {
        val film = bytes(100 * KIB)
        val job = film("night", total = film.size.toLong())
        share.put(onShare(job), film)
        val manager = manager()
        manager.enqueue(listOf(job))
        val done = manager.done("night")
        assertEquals(film.size.toLong(), done.sent)
        assertEquals(0, portal.linksGiven)
        assertTrue(share.partSizes(onShare(job)).isEmpty())
    }

    @Test
    fun `a file already there is marked skipped, and one that is sent is not`() {
        val film = bytes(100 * KIB)
        val there = film("night", total = film.size.toLong())
        share.put(onShare(there), film)
        portal.file("/other", film)
        val sent = film("other", total = film.size.toLong(), at = 2)
        val manager = manager()
        manager.enqueue(listOf(there, sent))
        assertTrue(manager.done("night").skipped)
        assertFalse(manager.done("other").skipped)
    }

    @Test
    fun `a file already there whose length is learnt late is not sent`() {
        val film = bytes(100 * KIB)
        portal.file("/night", film)
        val job = film("night")
        share.put(onShare(job), film)
        val manager = manager()
        manager.enqueue(listOf(job))
        val done = manager.done("night")
        assertTrue(done.skipped)
        assertEquals(film.size.toLong(), done.sent)
        assertEquals(film.size.toLong(), done.total)
        assertTrue(share.partSizes(onShare(job)).isEmpty())
    }

    @Test
    fun `a file of the same name and another length is sent and replaces it`() {
        val film = bytes(100 * KIB)
        portal.file("/known", film)
        portal.file("/late", film)
        val known = film("known", total = film.size.toLong())
        val late = film("late", at = 2)
        share.put(onShare(known), bytes(60 * KIB))
        share.put(onShare(late), bytes(60 * KIB))
        val manager = manager()
        manager.enqueue(listOf(known, late))
        assertFalse(manager.done("known").skipped)
        assertFalse(manager.done("late").skipped)
        assertArrayEquals(film, stored(known))
        assertArrayEquals(film, stored(late))
    }

    @Test
    fun `a job that replaces sends a file that is already there`() {
        val film = bytes(100 * KIB)
        portal.file("/known", film)
        portal.file("/late", film)
        val known = film("known", total = film.size.toLong()).copy(replace = true)
        val late = film("late", at = 2).copy(replace = true)
        // The same length, and other bytes: only sending it makes it match.
        share.put(onShare(known), bytes(100 * KIB, seed = 7))
        share.put(onShare(late), bytes(100 * KIB, seed = 7))
        val manager = manager()
        manager.enqueue(listOf(known, late))
        assertFalse(manager.done("known").skipped)
        assertFalse(manager.done("late").skipped)
        assertArrayEquals(film, stored(known))
        assertArrayEquals(film, stored(late))
    }

    @Test
    fun `a job that replaces is not sent twice once it is stored`() {
        val film = bytes(100 * KIB)
        // As the app finds it after a restart: every byte confirmed, and the
        // share has since stored the file.
        val job = film("night", total = film.size.toLong()).copy(replace = true, state = State.RUNNING, sent = film.size.toLong())
        share.put(onShare(job), film)
        val manager = manager()
        manager.enqueue(listOf(job))
        assertFalse(manager.done("night").skipped)
        assertTrue(share.partSizes(onShare(job)).isEmpty())
    }

    @Test
    fun `a file all there but not yet stored waits as storing`() {
        val film = bytes(100 * KIB)
        portal.file("/night", film)
        share.storingAsks = 4
        val manager = manager(timing = quick.copy(storingPoll = 100))
        val job = film("night", total = film.size.toLong())
        manager.enqueue(listOf(job))
        val storing = manager.await("night") { it.state == State.STORING }
        assertEquals(film.size.toLong(), storing.sent)
        assertTrue(manager.active.value)
        manager.done("night")
        assertArrayEquals(film, stored(job))
    }

    @Test
    fun `a share that fails to store is asked again, and not for ever`() {
        val film = bytes(100 * KIB)
        portal.file("/night", film)
        portal.file("/day", film)
        val manager = manager()

        share.storeFailures = 2
        val night = film("night", total = film.size.toLong())
        manager.enqueue(listOf(night))
        manager.done("night")
        assertArrayEquals(film, stored(night))

        share.storeFailures = 99
        manager.enqueue(listOf(film("day", total = film.size.toLong())))
        val failed = manager.failed("day")
        assertTrue(failed.error!!.startsWith("SAND could not store the file")) { failed.error }
        assertEquals(1, portal.hits("/day").size)
    }

    // --- playlists ----------------------------------------------------------

    private fun playlistFilm(): ByteArray {
        val init = bytes(20 * KIB, 1)
        val segments = List(3) { bytes((50 + 20 * it) * KIB, 10 + it) }
        portal.text(
            "/night",
            """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=800000
            low/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2800000,CODECS="avc1.4d401f,mp4a.40.2"
            high/index.m3u8
            """.trimIndent(),
        )
        portal.text(
            "/high/index.m3u8",
            "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-MAP:URI=\"init.mp4\"\n" +
                segments.indices.joinToString("") { "#EXTINF:4.0,\nseg$it.m4s\n" } + "#EXT-X-ENDLIST\n",
        )
        portal.file("/high/init.mp4", init)
        segments.forEachIndexed { i, segment -> portal.file("/high/seg$i.m4s", segment) }
        return init + segments.reduce { a, b -> a + b }
    }

    @Test
    fun `a film in segments is the best variant's, joined end to end`() {
        val film = playlistFilm()
        val manager = manager()
        val job = film("night")
        manager.enqueue(listOf(job))
        val done = manager.done("night")
        assertArrayEquals(film, stored(job))
        assertEquals(film.size.toLong(), done.total)
        assertTrue(portal.seen.none { it.path.startsWith("/low") })
        assertEquals("bytes */${film.size}", share.requests().last { it.path == onShare(job) }.contentRange)
        // The headers that came with the link go with every segment.
        assertEquals(1, portal.hits("/high/seg1.m4s").size)
    }

    @Test
    fun `a film in segments carries on from its note of where it was`() = runBlocking {
        val film = playlistFilm()
        // init (20 KiB) and segment 0 (50 KiB) are there, and 1000 bytes of segment 1.
        val held = 70 * KIB + 1000
        val job = film("night").copy(state = State.RUNNING, sent = held.toLong(), cursor = "2:1000")
        val client = WebDavClient(here(), http)
        client.mkdirs(listOf("Video club"))
        client.putPart(job.path, 0, film, 40 * KIB, null)
        val rest = film.copyOfRange(40 * KIB, held)
        assertEquals(PartAnswer.At(held.toLong()), client.putPart(job.path, 40L * KIB, rest, rest.size, null))

        val manager = manager(MemoryTransferStore(listOf(job)))
        manager.done("night")
        assertArrayEquals(film, stored(job))
        assertTrue(portal.hits("/high/init.mp4").isEmpty())
        assertTrue(portal.hits("/high/seg0.m4s").isEmpty())
        assertEquals("bytes=1000-", portal.hits("/high/seg1.m4s").single().range)
    }

    @Test
    fun `a film in segments whose place is not known starts again`() = runBlocking {
        val film = playlistFilm()
        val job = film("night").copy(state = State.RUNNING, sent = 5000, cursor = "0:5000")
        val client = WebDavClient(here(), http)
        client.mkdirs(listOf("Video club"))
        // The share holds more than the job remembers sending.
        client.putPart(job.path, 0, film, 9000, null)
        val manager = manager(MemoryTransferStore(listOf(job)))
        manager.done("night")
        assertArrayEquals(film, stored(job))
    }

    @Test
    fun `an encrypted stream is not saved`() {
        portal.text("/night", "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"k\"\n#EXTINF:4,\na.ts\n#EXT-X-ENDLIST\n")
        val manager = manager()
        manager.enqueue(listOf(film("night")))
        assertEquals("This stream is encrypted, and cannot be saved", manager.failed("night").error)
    }

    // --- recordings ---------------------------------------------------------

    @Test
    fun `a recording stops when its time is up, and ends with the question`() {
        val channel = bytes(4096 * KIB)
        portal.file("/news", channel, type = "video/mp2t", slow = 16L * KIB to 20L, length = false)
        val manager = manager()
        val job = recording("news", 700)
        manager.enqueue(listOf(job))
        val done = manager.done("news")

        val kept = stored(job)!!
        assertTrue(kept.size in 64 * KIB until channel.size) { "${kept.size}" }
        assertArrayEquals(channel.copyOf(kept.size), kept)
        assertEquals(kept.size.toLong(), done.sent)
        assertEquals(kept.size.toLong(), done.total)
        val sent = share.requests().filter { it.path == onShare(job) }
        assertEquals("bytes */${kept.size}", sent.last().contentRange)
        assertTrue(sent.filter { it.bodySize > 0 }.all { it.contentRange!!.endsWith("/*") })
        // It ran for about as long as was asked.
        assertTrue(done.finishedAt!! >= job.endsAt!!)
        assertTrue(done.finishedAt!! - job.endsAt!! < 3_000)
    }

    @Test
    fun `a recording whose stream ends is picked up again, and both halves kept`() {
        val before = bytes(100 * KIB, 1)
        val after = bytes(4096 * KIB, 2)
        val calls = AtomicInteger()
        portal.route("/news") { request ->
            if (calls.getAndIncrement() == 0) portal.serve(request, before) else portal.serve(request, after, slow = 16L * KIB to 20L)
        }
        val manager = manager()
        val job = recording("news", 700)
        manager.enqueue(listOf(job))
        manager.done("news")

        val kept = stored(job)!!
        assertTrue(kept.size > before.size)
        assertArrayEquals(before, kept.copyOf(before.size))
        assertArrayEquals(after.copyOf(kept.size - before.size), kept.copyOfRange(before.size, kept.size))
        assertEquals(2, portal.hits("/news").map { it.token }.toSet().size)
    }

    @Test
    fun `a recording keeps going while the share drops parts`() {
        val channel = bytes(4096 * KIB)
        portal.file("/news", channel, type = "video/mp2t", slow = 16L * KIB to 20L, length = false)
        share.fail(Fault.DISCARD, Fault.DROP)
        val manager = manager()
        val job = recording("news", 700)
        manager.enqueue(listOf(job))
        manager.done("news")
        val kept = stored(job)!!
        assertArrayEquals(channel.copyOf(kept.size), kept)
    }

    @Test
    fun `a live playlist's segments are each taken once`() {
        val segments = (10..13).associateWith { bytes(40 * KIB, it) }
        segments.forEach { (n, body) -> portal.file("/live/s$n.ts", body, type = "video/mp2t") }
        val reads = AtomicInteger()
        portal.route("/news") {
            // The window slides: 10 11, then 11 12, then 12 13 for good.
            val first = 10 + minOf(reads.getAndIncrement(), 2)
            MockResponse().addHeader("Content-Type", "application/x-mpegURL").setBody(
                "#EXTM3U\n#EXT-X-TARGETDURATION:1\n#EXT-X-MEDIA-SEQUENCE:$first\n" +
                    "#EXTINF:1.0,\nlive/s$first.ts\n#EXTINF:1.0,\nlive/s${first + 1}.ts\n",
            )
        }
        val manager = manager()
        val job = recording("news", 800)
        manager.enqueue(listOf(job))
        manager.done("news")

        assertArrayEquals(segments.values.reduce { a, b -> a + b }, stored(job))
        (10..13).forEach { assertEquals(1, portal.hits("/live/s$it.ts").size) { "segment $it" } }
        assertTrue(reads.get() > 3)
        // One link did for the whole recording.
        assertEquals(1, portal.linksGiven)
    }

    @Test
    fun `a recording stopped early is stored with what it had`() {
        val channel = bytes(4096 * KIB)
        portal.file("/news", channel, type = "video/mp2t", slow = 16L * KIB to 20L, length = false)
        val manager = manager()
        val job = recording("news", 60_000)
        manager.enqueue(listOf(job))
        val running = manager.await("news") { it.sent >= 128 * KIB }
        val asked = System.currentTimeMillis()

        manager.stop("news")
        val done = manager.done("news")
        val kept = stored(job)!!
        assertTrue(kept.size >= running.sent) { "${kept.size}" }
        assertArrayEquals(channel.copyOf(kept.size), kept)
        assertEquals(kept.size.toLong(), done.sent)
        assertEquals(kept.size.toLong(), done.total)
        // It ended when asked, not a minute later, and the job says so.
        assertTrue(done.endsAt!! in asked..asked + 1_000)
        assertTrue(done.finishedAt!! in asked..asked + 5_000)
        assertTrue(share.requests().none { it.method == "DELETE" })
        assertEquals("bytes */${kept.size}", share.requests().last { it.path == onShare(job) }.contentRange)
        // Stopping what has ended changes nothing.
        manager.stop("news")
        assertEquals(done, manager.jobs.value.single())
    }

    @Test
    fun `a recording is stopped at once even while its channel is sending nothing`() {
        // About 40 KiB, and then nothing for two seconds at a time.
        val channel = bytes(400 * KIB)
        portal.file("/news", channel, type = "video/mp2t", slow = 40L * KIB to 2_000L, length = false)
        val manager = manager()
        val job = recording("news", 60_000)
        manager.enqueue(listOf(job))
        eventually { portal.hits("/news").isNotEmpty() }
        // The first of it has been read and the channel has gone quiet: the recording is waiting on it.
        Thread.sleep(500)
        assertEquals(0, manager.jobs.value.single().sent)

        val asked = System.currentTimeMillis()
        manager.stop("news")
        val done = manager.done("news")
        // It did not wait for the channel to speak again, and what it had in hand was kept.
        assertTrue(done.finishedAt!! - asked < 1_000) { "${done.finishedAt!! - asked} ms\n" + logs.joinToString("\n") }
        val kept = stored(job)!!
        assertTrue(kept.size in 39 * KIB..40 * KIB) { "${kept.size}" }
        assertArrayEquals(channel.copyOf(kept.size), kept)
        assertTrue(share.requests().none { it.method == "DELETE" })
    }

    @Test
    fun `stopping a file is cancelling it`() {
        val film = bytes(640 * KIB)
        portal.file("/night", film, slow = 32L * KIB to 25L)
        val manager = manager()
        val job = film("night", total = film.size.toLong())
        manager.enqueue(listOf(job))
        manager.await("night") { it.sent >= 128 * KIB }
        manager.stop("night")
        assertEquals(State.CANCELLED, manager.jobs.value.single().state)
        eventually { share.arrived(onShare(job)) == null }
        assertNull(stored(job))
        assertTrue(share.requests().any { it.method == "DELETE" && it.path == onShare(job) })
    }

    @Test
    fun `a recording says how fast it is going`() {
        portal.file("/news", bytes(4096 * KIB), type = "video/mp2t", slow = 16L * KIB to 50L, length = false)
        val manager = manager()
        manager.enqueue(listOf(recording("news", 60_000)))
        val began = System.currentTimeMillis()
        val going = manager.await("news", within = 2_500) { it.state == State.RUNNING && it.bytesPerSecond > 0 }
        // 16 KiB every 50 ms is 320 KiB a second, less what the server takes to send it.
        assertTrue(going.bytesPerSecond in 120L * KIB..400L * KIB) { "${going.bytesPerSecond} B/s after ${System.currentTimeMillis() - began} ms" }
        manager.stop("news")
        assertEquals(0, manager.done("news").bytesPerSecond)
    }

    // --- speed ---------------------------------------------------------------

    @Test
    fun `a file that fits in one part says how fast it is going while it goes`() {
        // 64 KiB every 100 ms: 640 KiB a second, less what the server takes to send it.
        val nominal = 640L * KIB
        val film = bytes(2048 * KIB)
        portal.file("/night", film, slow = 64L * KIB to 100L)
        share.maxPartSize = 64L shl 20
        val saves = AtomicInteger()
        val store = object : TransferStore {
            override fun load(): List<TransferJob> = emptyList()
            override fun save(jobs: List<TransferJob>) {
                saves.incrementAndGet()
            }
        }
        val manager = manager(store, timing = quick.copy(checkpointEvery = 1_000))
        val seen = CopyOnWriteArrayList<TransferJob>()
        scopes.last().launch(Dispatchers.Unconfined) { manager.jobs.collect { all -> all.firstOrNull()?.let { seen += it } } }
        val job = film("night", total = film.size.toLong())
        manager.enqueue(listOf(job))
        assertEquals(0, manager.jobs.value.single().bytesPerSecond)

        // Well before the one part is confirmed, there is a number to show.
        val going = manager.await("night", within = 2_500) { it.state == State.RUNNING && it.bytesPerSecond > 0 }
        assertEquals(0, going.sent)
        val done = manager.done("night")
        assertArrayEquals(film, stored(job))
        assertEquals(listOf(film.size.toLong()), share.partSizes(onShare(job)))

        val readings = seen.filter { it.state == State.RUNNING && it.bytesPerSecond > 0 }.map { it.bytesPerSecond }.distinct()
        assertTrue(readings.size >= 2) { "$readings" }
        assertTrue(readings.all { it in nominal * 4 / 10..nominal * 12 / 10 }) { "$readings against $nominal" }
        // It is a reading, not progress: nothing is counted as sent by it, and it is not written down.
        assertTrue(seen.filter { it.state == State.RUNNING }.all { it.sent == 0L })
        assertEquals(0, done.bytesPerSecond)
        assertTrue(saves.get() <= 5) { "${saves.get()} saves" }
    }

    @Test
    fun `a job that is being stored says no speed`() {
        val film = bytes(100 * KIB)
        portal.file("/night", film)
        share.storingAsks = 6
        val manager = manager(timing = quick.copy(storingPoll = 100, speedEvery = 20))
        manager.enqueue(listOf(film("night", total = film.size.toLong())))
        manager.await("night") { it.state == State.STORING }
        val seen = CopyOnWriteArrayList<TransferJob>()
        scopes.last().launch(Dispatchers.Unconfined) { manager.jobs.collect { all -> seen += all.single() } }
        manager.done("night")
        assertTrue(seen.all { it.bytesPerSecond == 0L }) { "${seen.map { it.state to it.bytesPerSecond }}" }
    }

    @Test
    fun `a recording whose time passed while the app was away keeps what reached the share`() = runBlocking {
        val part = bytes(5000)
        val late = recording("late", -1_000).copy(state = State.RUNNING, sent = 5000)
        val never = recording("never", -1_000)
        val client = WebDavClient(here(), http)
        client.mkdirs(listOf("Recordings"))
        client.putPart(late.path, 0, part, part.size, null)

        val manager = manager(MemoryTransferStore(listOf(late, never)))
        val done = manager.done("late")
        assertArrayEquals(part, stored(late))
        assertEquals(5000, done.total)
        assertEquals("The recording time has passed", manager.failed("never").error)
        assertEquals(0, portal.linksGiven)
    }

    @Test
    fun `a channel that sends nothing leaves a failure, not an empty file`() {
        val manager = manager()
        val job = recording("news", 300)
        manager.enqueue(listOf(job))
        assertEquals("The channel sent nothing to record", manager.failed("news").error)
        assertNull(stored(job))
    }

    // --- the queue ----------------------------------------------------------

    @Test
    fun `files go one at a time, and a recording alongside`() {
        val film = bytes(256 * KIB)
        portal.file("/one", film, slow = 32L * KIB to 25L)
        portal.file("/two", film)
        portal.file("/news", bytes(4096 * KIB), type = "video/mp2t", slow = 16L * KIB to 20L, length = false)
        val manager = manager()
        val history = CopyOnWriteArrayList<List<TransferJob>>()
        scopes.last().launch(Dispatchers.Unconfined) { manager.jobs.collect { history += it } }

        // Asked for in this order; the older film goes first whatever the order.
        val two = film("two", film.size.toLong(), at = 20)
        val one = film("one", film.size.toLong(), at = 10)
        manager.enqueue(listOf(two, one, recording("news", 500)))
        manager.await("one") { it.state == State.RUNNING && it.sent > 0 }
        val meanwhile = manager.jobs.value.associate { it.id to it.state }
        assertEquals(State.QUEUED, meanwhile["two"])
        assertEquals(State.RUNNING, meanwhile["news"])

        listOf("one", "two", "news").forEach { manager.done(it) }
        fun State.busy() = this == State.RUNNING || this == State.STORING
        assertTrue(history.none { all -> all.count { it.kind == Kind.FILE && it.state.busy() } > 1 })
        val puts = share.requests().filter { it.method == "PUT" }
        assertTrue(puts.indexOfLast { it.path == onShare(one) } < puts.indexOfFirst { it.path == onShare(two) })
        eventually { !manager.active.value }
    }

    @Test
    fun `a cancelled job stops, is dropped from the share, and can be tried again`() {
        val film = bytes(640 * KIB)
        portal.file("/night", film, slow = 32L * KIB to 25L)
        portal.file("/next", bytes(10 * KIB))
        val manager = manager()
        val job = film("night", total = film.size.toLong(), at = 1)
        val next = film("next", at = 2)
        manager.enqueue(listOf(job, next))
        manager.await("night") { it.sent >= 128 * KIB }

        manager.cancel("night")
        assertEquals(State.CANCELLED, manager.jobs.value.first { it.id == "night" }.state)
        eventually { share.arrived(onShare(job)) == null }
        assertNull(stored(job))
        // The queue moves on.
        manager.done("next")
        assertEquals(State.CANCELLED, manager.jobs.value.first { it.id == "night" }.state)
        eventually { !manager.active.value }
        val parts = share.partSizes(onShare(job)).size
        Thread.sleep(150)
        assertEquals(parts, share.partSizes(onShare(job)).size)

        manager.retry("night")
        manager.done("night")
        assertArrayEquals(film, stored(job))
    }

    @Test
    fun `cancelling all stops every file, starts none, and leaves a recording be`() {
        val film = bytes(640 * KIB)
        portal.file("/one", film, slow = 32L * KIB to 25L)
        portal.file("/two", film)
        portal.file("/three", film)
        portal.file("/news", bytes(4096 * KIB), type = "video/mp2t", slow = 16L * KIB to 20L, length = false)
        val manager = manager()
        val history = CopyOnWriteArrayList<List<TransferJob>>()
        scopes.last().launch(Dispatchers.Unconfined) { manager.jobs.collect { history += it } }
        val one = film("one", film.size.toLong(), at = 1)
        manager.enqueue(listOf(one, film("two", film.size.toLong(), at = 2), film("three", film.size.toLong(), at = 3), recording("news", 500)))
        manager.await("one") { it.sent >= 128 * KIB }

        manager.cancelAll()
        for (id in listOf("one", "two", "three")) {
            val now = manager.jobs.value.first { it.id == id }
            assertEquals(State.CANCELLED, now.state)
            assertEquals(0L, now.bytesPerSecond)
            assertTrue(now.finishedAt != null)
        }
        // What the share held of the one under way is dropped.
        eventually { share.arrived(onShare(one)) == null }
        // The recording is not a download, and goes on to its end.
        manager.done("news")
        eventually { !manager.active.value }
        assertTrue(history.none { all -> all.any { it.id != "one" && it.kind == Kind.FILE && it.state == State.RUNNING } })
        // With nothing left to cancel it does nothing.
        manager.cancelAll()
        assertEquals(State.DONE, manager.jobs.value.first { it.id == "news" }.state)

        // Each can be tried again, as one cancelled by itself can.
        manager.retry("one")
        manager.done("one")
        assertArrayEquals(film, stored(one))
    }

    @Test
    fun `paused files wait where they are, and carry on from there when resumed`() {
        val film = bytes(640 * KIB)
        portal.file("/one", film, slow = 32L * KIB to 25L)
        portal.file("/two", bytes(10 * KIB))
        portal.file("/later", bytes(10 * KIB))
        portal.file("/news", bytes(4096 * KIB), type = "video/mp2t", slow = 16L * KIB to 20L, length = false)
        val store = MemoryTransferStore()
        val manager = manager(store)
        val one = film("one", film.size.toLong(), at = 1)
        manager.enqueue(listOf(one, film("two", at = 2), recording("news", 300)))
        manager.await("one") { it.sent >= 128 * KIB }

        manager.pauseAll()
        for (id in listOf("one", "two")) {
            val now = manager.jobs.value.first { it.id == id }
            assertEquals(State.PAUSED, now.state)
            assertEquals(0L, now.bytesPerSecond)
        }
        // A channel does not wait: the recording goes on, and once it is over nothing is under way.
        manager.done("news")
        eventually { !manager.active.value }
        // The share keeps what it had, and is sent no more.
        assertTrue((share.arrived(onShare(one)) ?: 0L) >= 128 * KIB)
        val parts = share.partSizes(onShare(one)).size
        Thread.sleep(150)
        assertEquals(parts, share.partSizes(onShare(one)).size)
        // A paused job is not removed, and is written down as paused.
        manager.remove("one")
        eventually { store.load().filter { it.kind == Kind.FILE }.map { it.state } == listOf(State.PAUSED, State.PAUSED) }
        // One asked for since is not paused.
        manager.enqueue(listOf(film("later", at = 5)))
        manager.done("later")
        assertEquals(State.PAUSED, manager.jobs.value.first { it.id == "two" }.state)

        manager.resumeAll()
        manager.done("one")
        manager.done("two")
        assertArrayEquals(film, stored(one))
        // From where it was: the front of the file was sent the once.
        assertEquals(1, share.requests().count { it.method == "PUT" && it.path == onShare(one) && it.contentRange?.startsWith("bytes 0-") == true })
    }

    @Test
    fun `a paused file is cancelled, and dropped from the share`() {
        val film = bytes(640 * KIB)
        portal.file("/one", film, slow = 32L * KIB to 25L)
        val manager = manager()
        val one = film("one", film.size.toLong(), at = 1)
        manager.enqueue(listOf(one, film("two", at = 2)))
        manager.await("one") { it.sent >= 128 * KIB }
        manager.pauseAll()

        manager.cancelAll()
        assertEquals(listOf(State.CANCELLED, State.CANCELLED), manager.jobs.value.map { it.state })
        eventually { share.arrived(onShare(one)) == null }
        // Resuming finds nothing paused.
        manager.resumeAll()
        assertEquals(State.CANCELLED, manager.jobs.value.first { it.id == "one" }.state)
    }

    @Test
    fun `a job that failed says why, and can be tried again`() {
        val manager = manager()
        val job = film("night")
        manager.enqueue(listOf(job))
        val failed = manager.failed("night")
        assertEquals("The portal refused to send this (HTTP 404)", failed.error)
        assertTrue(failed.finishedAt != null)
        assertEquals(quick.sourceFailures, portal.linksGiven)

        val film = bytes(50 * KIB)
        portal.file("/night", film)
        manager.retry("night")
        val done = manager.done("night")
        assertNull(done.error)
        assertArrayEquals(film, stored(job))
    }

    @Test
    fun `a portal that gives no link fails the job in plain words`() {
        val manager = manager(links = { throw IllegalStateException("portal says no") })
        manager.enqueue(listOf(film("night")))
        assertEquals("The portal gave no link to this", manager.failed("night").error)
    }

    @Test
    fun `a job there is no asking for fails at once, in the words it was given`() {
        var asked = 0
        val manager = manager(
            links = {
                asked++
                throw Unobtainable("Queued without a cmd")
            },
        )
        manager.enqueue(listOf(film("night"), film("next", at = 2)))
        assertEquals("Queued without a cmd", manager.failed("night").error)
        assertEquals("Queued without a cmd", manager.failed("next").error)
        // Asked once each: trying again would be told the same.
        assertEquals(2, asked)

        // So there is no trying again, and they go with whatever else is finished.
        assertFalse(manager.failed("night").retryable)
        manager.retry("night")
        assertEquals(State.FAILED, manager.jobs.value.first { it.id == "night" }.state)
        assertEquals(2, asked)
        manager.clearFinished()
        assertTrue(manager.jobs.value.isEmpty())
    }

    @Test
    fun `a job the portal refused can be tried again, and is kept until it is removed`() {
        val manager = manager(links = { throw IllegalStateException("portal says no") })
        manager.enqueue(listOf(film("night")))
        assertTrue(manager.failed("night").retryable)
        manager.clearFinished()
        assertEquals(listOf("night"), manager.jobs.value.map { it.id })
    }

    @Test
    fun `no share, or one that will not have us, fails the job in plain words`() {
        portal.file("/night", bytes(10 * KIB))
        val none = manager(to = { null })
        none.enqueue(listOf(film("night")))
        assertEquals("SAND is not set up. Add its address in Settings.", none.failed("night").error)

        val wrong = manager(to = { here().copy(password = "guess") })
        wrong.enqueue(listOf(film("night")))
        assertEquals("The password for SAND was not accepted", wrong.failed("night").error)

        share.takesParts = false
        val old = manager()
        old.enqueue(listOf(film("night")))
        assertEquals("This server does not take a file in parts. SAND Harbor needs updating.", old.failed("night").error)
        assertEquals(0, portal.linksGiven)
    }

    @Test
    fun `a share that is away for a moment is waited for`() {
        val film = bytes(100 * KIB)
        portal.file("/night", film)
        share.answerAll = 503
        val manager = manager()
        val job = film("night")
        manager.enqueue(listOf(job))
        Thread.sleep(100)
        assertEquals(State.RUNNING, manager.jobs.value.single().state)
        share.answerAll = null
        manager.done("night")
        assertArrayEquals(film, stored(job))
    }

    @Test
    fun `the list is kept, and tidied when asked`() {
        val film = bytes(10 * KIB)
        portal.file("/a", film)
        portal.file("/b", film, slow = 1L * KIB to 100L)
        val store = MemoryTransferStore()
        val manager = manager(store)
        manager.enqueue(listOf(film("a", at = 1), film("a", at = 5), film("missing", at = 2), film("b", at = 3)))
        assertEquals(listOf("a", "missing", "b"), manager.jobs.value.map { it.id })
        manager.enqueue(listOf(film("a", at = 9)))
        assertEquals(3, manager.jobs.value.size)

        manager.done("a")
        manager.failed("missing")
        manager.await("b") { it.state == State.RUNNING }
        // A job under way is not removed, only cancelled.
        manager.remove("b")
        assertEquals(3, manager.jobs.value.size)
        manager.cancel("b")
        manager.cancel("b")
        manager.retry("a")
        assertEquals(listOf(State.DONE, State.FAILED, State.CANCELLED), manager.jobs.value.map { it.state })

        manager.clearFinished()
        assertEquals(listOf("missing"), manager.jobs.value.map { it.id })
        eventually { store.load().map { it.id } == listOf("missing") }
        manager.remove("missing")
        manager.remove("nobody")
        assertTrue(manager.jobs.value.isEmpty())
        eventually { store.load().isEmpty() }
    }
}
