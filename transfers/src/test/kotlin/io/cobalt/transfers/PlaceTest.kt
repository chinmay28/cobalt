package io.cobalt.transfers

import io.cobalt.webdav.DavError
import io.cobalt.webdav.DavException
import io.cobalt.webdav.PartAnswer
import io.cobalt.webdav.Share
import io.cobalt.webdav.fake.FakeShare
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.random.Random

private const val KIB = 1024
private const val MIB = 1024 * KIB

/**
 * The places that are not SAND's share: a folder on the device, and a WebDAV
 * share that takes no file in parts. (The Go server's are localdir, and
 * transfers/places_test.go.)
 */
class PlaceTest {
    @TempDir
    lateinit var temp: File

    private val share = FakeShare()
    private val portal = Portal()
    private val http = OkHttpClient()
    private val scopes = ArrayList<CoroutineScope>()

    private val quick = Timing(
        backoff = { 10 }, sinkPatience = 3_000, livePartPatience = 400, storingPoll = 20, storeTries = 3,
        liveFlushAfter = 150, checkpointEvery = 0, sourceFailures = 5, restarts = 3, reloadShare = 0.05, reloadSoonest = 40,
    )

    @AfterEach
    fun stop() {
        scopes.forEach { it.cancel() }
        share.close()
        portal.close()
    }

    private fun bytes(n: Int) = Random(n).nextBytes(n)

    private fun errorOf(block: suspend () -> Unit): DavError =
        assertThrows<DavException> { runBlocking { block() } }.error

    private fun manager(place: Place, store: TransferStore = MemoryTransferStore()): TransferManager {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default).also { scopes += it }
        return TransferManager(scope, store, portal.links, { place }, http, System::currentTimeMillis, {}, quick).also { it.start() }
    }

    private fun film(id: String, total: Long? = null) = TransferJob(
        id = id, kind = Kind.FILE, title = id, folder = "Video club", profileId = "p",
        origin = Origin.Media("vod", id, id, "cmd", "movie"), path = listOf("Video club", "$id.mkv"),
        total = total, createdAt = 1,
    )

    private fun recording(id: String, millis: Long) = TransferJob(
        id = id, kind = Kind.LIVE, title = id, folder = "Recordings", profileId = "p",
        origin = Origin.Live("7", 7, "News", "cmd"), path = listOf("Recordings", "$id.ts"),
        createdAt = 1, endsAt = System.currentTimeMillis() + millis,
    )

    private fun TransferManager.await(id: String, until: (TransferJob) -> Boolean): TransferJob = runBlocking {
        withTimeout(20_000) { jobs.first { all -> all.firstOrNull { it.id == id }?.let(until) == true }.first { it.id == id } }
    }

    private fun TransferManager.done(id: String): TransferJob =
        await(id) { !it.active }.also { assertEquals(State.DONE, it.state) { it.error.orEmpty() } }

    private fun inFolder(dir: File, job: TransferJob) = job.path.fold(dir) { at, name -> File(at, name) }

    private fun partial(file: File) = File(file.parentFile, "." + file.name + ".part")

    // --- the folder itself ---------------------------------------------------

    @Test
    fun `a file arrives in parts and has its name only when it is all there`() = runBlocking {
        val root = File(temp, "not/there/yet")
        val folder = FolderSink(root)
        assertFalse(folder.probe().whole)
        assertEquals(emptyList<String>(), root.list().orEmpty().toList())
        folder.mkdirs(listOf("Series", "", "Night Shift"))
        val data = bytes(3000)
        val path = listOf("Series", "Night Shift", "Episode 1.mkv")
        val final = File(root, "Series/Night Shift/Episode 1.mkv")
        var sent = 0

        assertEquals(PartAnswer.At(0), folder.ask(path, 3000))
        assertEquals(PartAnswer.At(1000), folder.putPart(path, 0, data, 1000, 3000) { sent += it })
        assertEquals(PartAnswer.At(2000), folder.putPart(path, 1000, data.copyOfRange(1000, 2000), 1000, 3000) { sent += it })
        assertFalse(final.exists())
        // Someone else carries on: what is there is asked, not remembered.
        val again = FolderSink(root)
        assertEquals(PartAnswer.At(2000), again.ask(path, 3000))
        assertEquals(PartAnswer.Stored, again.putPart(path, 2000, data.copyOfRange(2000, 3000), 1000, 3000) { sent += it })

        assertArrayEquals(data, final.readBytes())
        assertEquals(listOf("Episode 1.mkv"), final.parentFile.list()!!.toList())
        assertEquals(3000, sent)
        // Stored, it says so to whoever asks with its length, and to nobody else.
        assertEquals(PartAnswer.Stored, folder.ask(path, 3000))
        assertEquals(PartAnswer.At(0), folder.ask(path, 2999))
        assertEquals(PartAnswer.At(0), folder.ask(path, null))
    }

    @Test
    fun `a part out of place is not taken by a folder`() = runBlocking {
        val folder = FolderSink(temp)
        val data = bytes(1000)
        val path = listOf("a.bin")
        assertEquals(PartAnswer.At(0), folder.putPart(path, 500, data.copyOfRange(500, 1000), 500, 1000))
        assertEquals(PartAnswer.At(400), folder.putPart(path, 0, data, 400, 1000))
        assertEquals(PartAnswer.At(400), folder.putPart(path, 500, data.copyOfRange(500, 1000), 500, 1000))
        // A part at 0 begins the file again, over what was there.
        assertEquals(PartAnswer.At(600), folder.putPart(path, 0, data, 600, 1000))
        assertEquals(PartAnswer.Stored, folder.putPart(path, 600, data.copyOfRange(600, 1000), 400, 1000))
        assertArrayEquals(data, File(temp, "a.bin").readBytes())
    }

    @Test
    fun `a file of unknown length ends when its length is said, and one saved again replaces the one there`() = runBlocking {
        val folder = FolderSink(temp)
        val data = bytes(5000)
        val path = listOf("rec.ts")
        assertEquals(PartAnswer.At(3000), folder.putPart(path, 0, data, 3000, null))
        assertEquals(PartAnswer.At(5000), folder.putPart(path, 3000, data.copyOfRange(3000, 5000), 2000, null))
        assertEquals(PartAnswer.At(5000), folder.ask(path, null))
        assertEquals(PartAnswer.Stored, folder.ask(path, 5000))
        assertArrayEquals(data, File(temp, "rec.ts").readBytes())

        // More on its way than the file holds is not this file.
        File(temp, ".rec.ts.part").writeBytes(bytes(50))
        assertEquals(PartAnswer.At(0), folder.ask(path, 10))
        assertEquals(PartAnswer.Stored, folder.putPart(path, 0, data, 10, 10))
        assertArrayEquals(data.copyOf(10), File(temp, "rec.ts").readBytes())
    }

    @Test
    fun `delete removes what is there, and minds nothing being there`() = runBlocking {
        val folder = FolderSink(temp)
        folder.delete(listOf("Films", "a.bin"))
        folder.mkdirs(listOf("Films"))
        assertEquals(PartAnswer.At(4), folder.putPart(listOf("Films", "a.bin"), 0, bytes(4), 4, 10))
        assertEquals(PartAnswer.Stored, folder.putPart(listOf("Films", "b.bin"), 0, bytes(4), 4, 4))
        folder.delete(listOf("Films", "a.bin"))
        folder.delete(listOf("Films", "b.bin"))
        assertEquals(emptyList<String>(), File(temp, "Films").list()!!.toList())
    }

    @Test
    fun `names that lead out of the folder are refused, and what is wrong with a folder is said`() {
        val root = File(temp, "in")
        val folder = FolderSink(root)
        for (path in listOf(listOf("..", "out.bin"), listOf("Films", "..", "..", "out.bin"), listOf(".."), listOf("a/../../out.bin"), listOf("a\\b"))) {
            assertTrue(errorOf { folder.putPart(path, 0, bytes(4), 4, 4) } is DavError.Refused) { "$path" }
            assertTrue(errorOf { folder.ask(path, 4) } is DavError.Refused) { "$path" }
            assertTrue(errorOf { folder.delete(path) } is DavError.Refused) { "$path" }
        }
        assertTrue(errorOf { folder.mkdirs(listOf("Films", "..")) } is DavError.Refused)
        assertEquals(emptyList<String>(), temp.walkTopDown().filter { it.isFile }.map { it.name }.toList())

        assertEquals(DavError.NoFolder, errorOf { FolderSink(File("not/absolute")).probe() })
        // A file where the folder should be.
        val blocked = File(temp, "file").apply { writeText("") }
        assertEquals(DavError.NoFolder, errorOf { FolderSink(File(blocked, "under")).probe() })
        // The folder a file is bound for is not there: the sender makes it and sends again, as with a share.
        assertEquals(DavError.NoFolder, errorOf { FolderSink(temp).putPart(listOf("Films", "a.bin"), 0, bytes(4), 4, 4) })
    }

    @Test
    fun `a place is tried by writing into it, and nothing is left`() = runBlocking {
        val dir = File(temp, "new/Cobalt")
        assertFalse(tryPlace(Place.Folder(dir), http).whole)
        assertEquals(emptyList<String>(), dir.list()!!.toList())
        assertEquals(dir.path, Place.Folder(dir).name)

        val there = Place.Dav(Share(share.url("Cobalt"), share.password))
        assertFalse(tryPlace(there, http).whole)
        share.takesParts = false
        assertTrue(tryPlace(there, http).whole)
        assertEquals(emptySet<String>(), share.stored())
        assertFalse(there.toString().contains(share.password))

        val blocked = File(temp, "file").apply { writeText("") }
        assertEquals(DavError.NoFolder, errorOf { tryPlace(Place.Folder(File(blocked, "x")), http) })
        assertEquals(DavError.WrongPassword, errorOf { tryPlace(Place.Dav(Share(share.url("Cobalt"), "guess")), http) })
    }

    // --- the queue, saving to them -------------------------------------------

    @Test
    fun `a film and a recording are saved into a folder`() {
        val dir = File(temp, "Cobalt")
        val film = bytes(300 * KIB)
        portal.file("/night", film)
        val channel = bytes(4096 * KIB)
        portal.file("/news", channel, type = "video/mp2t", slow = 16L * KIB to 20L, length = false)
        val manager = manager(Place.Folder(dir))
        val night = film("night", film.size.toLong())
        val news = recording("news", 500)
        manager.enqueue(listOf(night, news))

        assertEquals(film.size.toLong(), manager.done("night").sent)
        assertArrayEquals(film, inFolder(dir, night).readBytes())
        assertFalse(partial(inFolder(dir, night)).exists())

        val done = manager.done("news")
        val kept = inFolder(dir, news).readBytes()
        assertTrue(kept.size >= 16 * KIB) { "${kept.size}" }
        assertEquals(kept.size.toLong(), done.sent)
        assertArrayEquals(channel.copyOf(kept.size), kept)
        assertEquals(0, share.requests().size)
    }

    @Test
    fun `a file in a folder carries on where it was after the app is killed, and is removed when cancelled`() {
        // A part here is a mebibyte at least, so the file is several.
        val film = bytes(6 * MIB)
        portal.file("/one", film, slow = 256L * KIB to 25L)
        val store = MemoryTransferStore()
        val manager = manager(Place.Folder(temp), store)
        val one = film("one", film.size.toLong())
        manager.enqueue(listOf(one))
        manager.await("one") { it.sent >= 2 * MIB }
        scopes.forEach { it.cancel() }

        val final = inFolder(temp, one)
        Thread.sleep(200)
        val held = partial(final).readBytes()
        assertTrue(held.size >= 2 * MIB) { "${held.size}" }
        assertArrayEquals(film.copyOf(held.size), held)
        assertFalse(final.exists())

        val again = manager(Place.Folder(temp), store)
        again.done("one")
        assertArrayEquals(film, final.readBytes())
        // From where it was: the portal was not asked for the front again.
        val last = portal.hits("/one").last().range
        assertTrue(last != null && last != "bytes=0-") { "$last" }

        portal.file("/two", film, slow = 256L * KIB to 25L)
        val two = film("two", film.size.toLong())
        again.enqueue(listOf(two))
        again.await("two") { it.sent >= MIB }
        again.cancel("two")
        val until = System.currentTimeMillis() + 5_000
        while (partial(inFolder(temp, two)).exists()) {
            assertTrue(System.currentTimeMillis() < until) { "the cancelled file is still there" }
            Thread.sleep(10)
        }
    }

    @Test
    fun `a film and a recording are saved to a share that takes no parts, and a paused one begins again`() {
        share.takesParts = false
        val film = bytes(300 * KIB)
        portal.file("/night", film)
        val channel = bytes(4096 * KIB)
        portal.file("/news", channel, type = "video/mp2t", slow = 16L * KIB to 20L, length = false)
        val manager = manager(Place.Dav(Share(share.url("Cobalt"), share.password)))
        val night = film("night", film.size.toLong())
        val news = recording("news", 500)
        manager.enqueue(listOf(night, news))
        manager.done("night")
        assertArrayEquals(film, share.file("/Cobalt/Video club/night.mkv"))
        val done = manager.done("news")
        val kept = share.file("/Cobalt/Recordings/news.ts")!!
        assertEquals(kept.size.toLong(), done.sent)
        assertArrayEquals(channel.copyOf(kept.size), kept)
        assertTrue(share.requests().none { it.contentRange != null })

        val long = bytes(6 * MIB)
        portal.file("/one", long, slow = 256L * KIB to 25L)
        manager.enqueue(listOf(film("one", long.size.toLong())))
        manager.await("one") { it.sent >= 2 * MIB }
        manager.pauseAll()
        manager.await("one") { it.state == State.PAUSED }
        assertEquals(null, share.file("/Cobalt/Video club/one.mkv"))
        manager.resumeAll()
        manager.done("one")
        assertArrayEquals(long, share.file("/Cobalt/Video club/one.mkv"))
        // Nothing of it was kept, so the portal was asked from the front.
        val last = portal.hits("/one").last().range
        assertTrue(last == null || last == "bytes=0-") { "$last" }
    }
}
