package io.cobalt.webdav

import io.cobalt.webdav.fake.FakeShare
import io.cobalt.webdav.fake.FakeShare.Fault
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class WebDavClientTest {

    private val share = FakeShare()
    private val http = OkHttpClient()

    @AfterEach
    fun stop() = share.close()

    private fun client(folder: String = "Cobalt", password: String = share.password) =
        WebDavClient(Share(share.url(folder), password), http)

    private fun errorOf(block: suspend () -> Unit): DavError =
        assertThrows<DavException> { runBlocking { block() } }.error

    private fun bytes(n: Int) = ByteArray(n) { (it * 7 + it / 13).toByte() }

    @Test
    fun `the share's address ends in one slash however it was typed`() {
        assertEquals("http://sand.lan:8123/dav/Cobalt/", Share("http://sand.lan:8123/dav/Cobalt", "p").folder)
        assertEquals("http://sand.lan:8123/dav/Cobalt/", Share(" http://sand.lan:8123/dav/Cobalt// ", "p").folder)
    }

    @Test
    fun `probing says how large a part may be, and makes the folder`() = runBlocking {
        share.maxPartSize = 1234567
        assertEquals(ShareInfo(1234567), client("Films/Cobalt").probe())
        assertTrue(share.hasFolder("/Films/Cobalt"))
        // And again, with the folder there.
        assertEquals(ShareInfo(1234567), client("Films/Cobalt").probe())
    }

    @Test
    fun `a wrong password is told apart`() {
        assertEquals(DavError.WrongPassword, errorOf { client(password = "nope").probe() })
        assertEquals(DavError.WrongPassword, errorOf { client(password = "nope").ask(listOf("a.bin"), 10) })
    }

    @Test
    fun `a server that is not WebDAV, or takes no parts, is told apart`() {
        share.takesParts = false
        assertEquals(DavError.NoParts, errorOf { client().probe() })
        share.dav = false
        assertEquals(DavError.NotWebDav, errorOf { client().probe() })
        // An address off the share altogether.
        val elsewhere = WebDavClient(Share(share.server.url("/files/").toString(), share.password), http)
        assertEquals(DavError.NotWebDav, errorOf { elsewhere.probe() })
    }

    @Test
    fun `nothing answering is unreachable`() {
        val gone = MockWebServer().apply { start() }
        val url = gone.url("/dav/").toString()
        gone.shutdown()
        assertInstanceOf(DavError.Unreachable::class.java, errorOf { WebDavClient(Share(url, "p"), http).probe() })
        assertInstanceOf(DavError.Unreachable::class.java, errorOf { WebDavClient(Share("not an address", "p"), http).probe() })
    }

    @Test
    fun `folders are made one inside the next, and those there are left`() = runBlocking {
        val client = client()
        client.mkdirs(listOf("Series", "Night Shift", "Season 1"))
        assertTrue(share.hasFolder("/Cobalt/Series/Night Shift/Season 1"))
        client.mkdirs(listOf("Series", "Night Shift", "Season 2"))
        assertTrue(share.hasFolder("/Cobalt/Series/Night Shift/Season 2"))
        client.mkdirs(emptyList())
    }

    @Test
    fun `a file goes in parts and is stored when the last lands`() = runBlocking {
        val client = client()
        client.mkdirs(listOf("Video club"))
        val body = bytes(2500)
        val path = listOf("Video club", "A film & its sequel?.mkv")

        assertEquals(PartAnswer.At(0), client.ask(path, 2500))
        assertEquals(PartAnswer.At(1000), client.putPart(path, 0, body.copyOfRange(0, 1000), 1000, 2500))
        assertEquals(PartAnswer.At(1000), client.ask(path, 2500))
        // Only the front of the buffer is sent.
        assertEquals(PartAnswer.At(2000), client.putPart(path, 1000, body.copyOfRange(1000, 2500), 1000, 2500))
        assertEquals(PartAnswer.Stored, client.putPart(path, 2000, body.copyOfRange(2000, 2500), 500, 2500))

        assertArrayEquals(body, share.file("/Cobalt/Video club/A film & its sequel?.mkv"))
        assertEquals(PartAnswer.Stored, client.ask(path, 2500))
        assertEquals(
            listOf("bytes 0-999/2500", "bytes 1000-1999/2500", "bytes 2000-2499/2500"),
            share.requests().filter { it.bodySize > 0 }.map { it.contentRange },
        )
    }

    @Test
    fun `a part's bytes are counted as they go out`() = runBlocking {
        val client = client()
        client.mkdirs(emptyList())
        val body = bytes(100_000)
        val counted = java.util.concurrent.CopyOnWriteArrayList<Int>()
        assertEquals(PartAnswer.Stored, client.putPart(listOf("a.bin"), 0, body, 90_000, 90_000) { counted += it })
        assertEquals(90_000, counted.sum())
        assertTrue(counted.size > 1)
        assertArrayEquals(body.copyOf(90_000), share.file("/Cobalt/a.bin"))
    }

    @Test
    fun `a file of unknown length ends with the question`() = runBlocking {
        val client = client()
        client.mkdirs(emptyList())
        val body = bytes(900)
        val path = listOf("live.ts")
        assertEquals(PartAnswer.At(400), client.putPart(path, 0, body, 400, null))
        assertEquals(PartAnswer.At(900), client.putPart(path, 400, body.copyOfRange(400, 900), 500, null))
        assertEquals(PartAnswer.At(900), client.ask(path, null))
        assertEquals(PartAnswer.Stored, client.ask(path, 900))
        assertArrayEquals(body, share.file("/Cobalt/live.ts"))
        assertEquals("bytes 0-399/*", share.requests().first { it.bodySize > 0 }.contentRange)
    }

    @Test
    fun `the answer says where the share is, whatever became of the part`() = runBlocking {
        val client = client()
        client.mkdirs(emptyList())
        val path = listOf("a.bin")
        val body = bytes(300)
        client.putPart(path, 0, body, 100, 300)

        // Out of place: refused, and told where.
        assertEquals(PartAnswer.At(100), client.putPart(path, 200, body, 100, 300))
        // Discarded: still where it was.
        share.fail(Fault.DISCARD)
        assertEquals(PartAnswer.At(100), client.putPart(path, 100, body, 100, 300))
        // The share forgot: back at nothing.
        share.forget()
        assertEquals(PartAnswer.At(0), client.putPart(path, 100, body, 100, 300))
        assertEquals(PartAnswer.At(0), client.ask(path, 300))
    }

    @Test
    fun `a file still being stored is all there and asked after again`() = runBlocking {
        val client = client()
        client.mkdirs(emptyList())
        share.storingAsks = 2
        val path = listOf("a.bin")
        assertEquals(PartAnswer.At(100), client.putPart(path, 0, bytes(100), 100, 100))
        assertEquals(PartAnswer.At(100), client.ask(path, 100))
        assertEquals(PartAnswer.Stored, client.ask(path, 100))
    }

    @Test
    fun `each refusal is its own error`() {
        runBlocking { client().mkdirs(emptyList()) }
        val part = bytes(10)
        val path = listOf("a.bin")

        assertEquals(DavError.NoFolder, errorOf { client().putPart(listOf("Nowhere", "a.bin"), 0, part, 10, 10) })

        share.uploadLimit = 5
        assertEquals(DavError.TooLarge, errorOf { client().putPart(path, 0, part, 10, 10) })
        share.uploadLimit = 0

        share.storeFailures = 1
        val failed = errorOf { client().putPart(path, 0, part, 10, 10) }
        assertInstanceOf(DavError.StoreFailed::class.java, failed)
        assertTrue((failed as DavError.StoreFailed).message.contains("not answering"))
        assertTrue(failed.passing)

        for ((code, want) in listOf(423 to DavError.Locked, 429 to DavError.Busy, 413 to DavError.TooLarge)) {
            share.answerAll = code
            assertEquals(want, errorOf { client().putPart(path, 0, part, 10, 10) })
        }
        share.answerAll = 500
        val refused = errorOf { client().ask(path, 10) }
        assertEquals(DavError.Refused(500, "refused"), refused)
        assertTrue(refused.passing)
        assertFalse(DavError.WrongPassword.passing)
    }

    @Test
    fun `a connection that drops is unreachable`() {
        runBlocking { client().mkdirs(emptyList()) }
        share.fail(Fault.DROP)
        assertInstanceOf(DavError.Unreachable::class.java, errorOf { client().putPart(listOf("a.bin"), 0, bytes(10), 10, 10) })
        assertEquals(null, share.arrived("/Cobalt/a.bin"))
    }

    @Test
    fun `delete gives an upload up, and nothing there is fine`() = runBlocking {
        val client = client()
        client.mkdirs(emptyList())
        client.putPart(listOf("a.bin"), 0, bytes(10), 10, 100)
        assertEquals(10L, share.arrived("/Cobalt/a.bin"))
        client.delete(listOf("a.bin"))
        assertEquals(null, share.arrived("/Cobalt/a.bin"))
        client.delete(listOf("a.bin"))
    }

    @Test
    fun `every error has a line a person can read`() {
        val url = "http://sand.lan:8123/dav/"
        val all = listOf(
            DavError.Unreachable(java.io.IOException("x")), DavError.WrongPassword, DavError.NotWebDav, DavError.NoParts,
            DavError.NoFolder, DavError.Locked, DavError.TooLarge, DavError.Busy, DavError.StoreFailed("no room"),
            DavError.Refused(500, "boom"), DavError.Refused(500, ""),
        )
        all.forEach { assertTrue(it.message(url).length > 10) }
        assertEquals("The share did not answer at $url", all[0].message(url))
        assertEquals("The share's password was not accepted", DavError.WrongPassword.message(url))
        assertEquals("There is no room left at $url", DavError.Full.message(url))
        assertEquals("Nothing may be written at $url", DavError.Denied.message(url))
        assertEquals("Saving to /sdcard/Download failed: input/output error", DavError.Refused(0, "input/output error").message("/sdcard/Download"))
    }

    @Test
    fun `a 202 that says no offset is refused`() {
        val odd = MockWebServer().apply { start() }
        odd.enqueue(MockResponse().setResponseCode(202))
        val client = WebDavClient(Share(odd.url("/dav/").toString(), "p"), http)
        assertInstanceOf(DavError.Refused::class.java, errorOf { client.ask(listOf("a"), 1) })
        odd.shutdown()
    }
}
