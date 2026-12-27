package io.cobalt.webdav

import io.cobalt.webdav.fake.FakeShare
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.concurrent.atomic.AtomicInteger

/** A NAS, or any WebDAV server that is not SAND Harbor: the file goes in one request. */
class WholeDavClientTest {

    private val share = FakeShare().apply { takesParts = false }
    private val http = OkHttpClient()
    private val opened = ArrayList<Sink>()

    @AfterEach
    fun stop() {
        opened.forEach { it.close() }
        share.close()
    }

    private fun whole(password: String = share.password) =
        WholeDavClient(Share(share.url("Cobalt"), password), http).also { opened += it }

    private fun errorOf(block: suspend () -> Unit): DavError =
        assertThrows<DavException> { runBlocking { block() } }.error

    private fun bytes(n: Int) = ByteArray(n) { (it * 7 + it / 13).toByte() }

    private fun puts() = share.requests().filter { it.method == "PUT" }

    @Test
    fun `a file goes to a plain share in one request, however many parts`() = runBlocking {
        val client = whole()
        assertEquals(true, client.probe().whole)
        client.mkdirs(listOf("Films"))
        val data = bytes(300_000)
        val path = listOf("Films", "a.mkv")
        val counted = AtomicInteger()
        val total = data.size.toLong()

        assertEquals(PartAnswer.At(100_000), client.putPart(path, 0, data, 100_000, total) { counted.addAndGet(it) })
        assertEquals(PartAnswer.At(100_000), client.ask(path, total))
        // The part's bytes are the front of what it is given, as a sender's buffer is.
        assertEquals(PartAnswer.At(200_000), client.putPart(path, 100_000, data.copyOfRange(100_000, 200_000), 100_000, total) { counted.addAndGet(it) })
        assertEquals(PartAnswer.Stored, client.putPart(path, 200_000, data.copyOfRange(200_000, 300_000), 100_000, total) { counted.addAndGet(it) })

        assertArrayEquals(data, share.file("/Cobalt/Films/a.mkv"))
        assertEquals(data.size, counted.get())
        assertEquals(1, puts().size)
        assertNull(puts().single().contentRange)
        assertEquals(setOf("/Cobalt/Films/a.mkv"), share.stored())
        // It is there now, and says so to whoever asks with its length.
        assertEquals(PartAnswer.Stored, whole().ask(path, total))
        assertEquals(PartAnswer.At(0), whole().ask(path, 5))
        assertEquals(PartAnswer.At(0), whole().ask(listOf("Films", "b.mkv"), 5))
    }

    @Test
    fun `a part out of place is not taken`() = runBlocking {
        val client = whole()
        client.probe()
        val data = bytes(1000)
        val path = listOf("a.bin")
        // Nothing is under way: a part in the middle has nowhere to go.
        assertEquals(PartAnswer.At(0), client.putPart(path, 500, data.copyOfRange(500, 1000), 500, 1000))
        assertEquals(PartAnswer.At(400), client.putPart(path, 0, data, 400, 1000))
        assertEquals(PartAnswer.At(400), client.putPart(path, 500, data.copyOfRange(500, 1000), 500, 1000))
        // A part at 0 begins it again.
        assertEquals(PartAnswer.At(600), client.putPart(path, 0, data, 600, 1000))
        assertEquals(PartAnswer.Stored, client.putPart(path, 600, data.copyOfRange(600, 1000), 400, 1000))
        assertArrayEquals(data, share.file("/Cobalt/a.bin"))
    }

    @Test
    fun `a file of unknown length ends when its length is said`() = runBlocking {
        val client = whole()
        client.probe()
        val data = bytes(5000)
        val path = listOf("rec.ts")
        assertEquals(PartAnswer.At(3000), client.putPart(path, 0, data, 3000, null))
        assertEquals(PartAnswer.At(5000), client.putPart(path, 3000, data.copyOfRange(3000, 5000), 2000, null))
        assertEquals(PartAnswer.At(5000), client.ask(path, null))
        assertEquals(PartAnswer.At(5000), client.ask(path, 4000))
        assertEquals(PartAnswer.Stored, client.ask(path, 5000))
        assertArrayEquals(data, share.file("/Cobalt/rec.ts"))
    }

    @Test
    fun `a plain share that says no says why`() {
        runBlocking { whole().probe() }
        val data = bytes(2000)
        assertEquals(DavError.WrongPassword, errorOf { whole("guess").probe() })
        assertEquals(DavError.WrongPassword, errorOf { whole("guess").putPart(listOf("a.bin"), 0, data, 2000, 2000) })

        val client = whole()
        share.answerAll = 507
        assertEquals(DavError.Full, errorOf { client.putPart(listOf("a.bin"), 0, data, 2000, 2000) })
        share.answerAll = null
        // Having failed, nothing is under way: it begins again.
        assertEquals(PartAnswer.At(0), runBlocking { client.ask(listOf("a.bin"), 2000) })
        assertEquals(DavError.NoFolder, errorOf { client.putPart(listOf("No such folder", "a.bin"), 0, data, 2000, 2000) })

        share.dav = false
        assertEquals(DavError.NotWebDav, errorOf { client.probe() })
    }

    @Test
    fun `an interrupted file begins again`() = runBlocking {
        val server = MockWebServer().apply { start() }
        // Hung up on half-way through the file; then nothing there to be asked after.
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_DURING_REQUEST_BODY))
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setResponseCode(201))
        server.enqueue(MockResponse().setResponseCode(201))
        val client = WholeDavClient(Share(server.url("/dav/").toString(), "p"), http).also { opened += it }
        val data = bytes(4 shl 20)
        val total = data.size.toLong()
        val path = listOf("a.bin")

        val failed = assertThrows<DavException> {
            runBlocking {
                var at = 0
                while (at < data.size) {
                    client.putPart(path, at.toLong(), data.copyOfRange(at, at + (1 shl 20)), 1 shl 20, total)
                    at += 1 shl 20
                }
            }
        }
        assertTrue(failed.error.passing) { "${failed.error}" }
        assertEquals(PartAnswer.At(0), client.ask(path, total))

        assertEquals(PartAnswer.At(1L shl 20), client.putPart(path, 0, data, 1 shl 20, total))
        assertEquals(PartAnswer.Stored, client.putPart(path, 1L shl 20, data.copyOfRange(1 shl 20, data.size), data.size - (1 shl 20), total))
        server.takeRequest()
        server.takeRequest()
        assertEquals(total, server.takeRequest().bodySize)
        assertEquals("MOVE", server.takeRequest().method)
        server.shutdown()
    }

    @Test
    fun `closing gives up the file under way`() = runBlocking {
        val client = whole()
        client.probe()
        val data = bytes(1000)
        val path = listOf("a.bin")
        assertEquals(PartAnswer.At(500), client.putPart(path, 0, data, 500, 1000))
        client.close()
        assertThrows<DavException> { runBlocking { client.putPart(path, 500, data.copyOfRange(500, 1000), 500, 1000) } }
        assertEquals(PartAnswer.At(0), client.ask(path, 1000))
        assertNull(share.file("/Cobalt/a.bin"))
    }

    @Test
    fun `a file has its name on a plain share only once it is whole`() = runBlocking {
        val client = whole()
        client.probe()
        client.mkdirs(listOf("Films"))
        val data = bytes(1000)
        val path = listOf("Films", "a.mkv")
        // What an earlier try left behind, and an older file under the name.
        share.put("/Cobalt/Films/.a.mkv.part", "half of an earlier try".toByteArray())
        share.put("/Cobalt/Films/a.mkv", "an older file".toByteArray())

        assertEquals(PartAnswer.At(500), client.putPart(path, 0, data, 500, 1000))
        assertEquals("an older file", String(share.file("/Cobalt/Films/a.mkv")!!))
        assertEquals(PartAnswer.Stored, client.putPart(path, 500, data.copyOfRange(500, 1000), 500, 1000))
        assertArrayEquals(data, share.file("/Cobalt/Films/a.mkv"))
        assertEquals(setOf("/Cobalt/Films/a.mkv"), share.stored())

        // Deleting takes both: what is stored, and what was on its way.
        share.put("/Cobalt/Films/.a.mkv.part", "half of a later try".toByteArray())
        client.delete(path)
        assertEquals(emptySet<String>(), share.stored())
        client.delete(path)
    }

    @Test
    fun `parts go where they are taken, and the whole file where not`() = runBlocking {
        val data = bytes(3000)
        for (takesParts in listOf(true, false)) {
            share.takesParts = takesParts
            val sink = DavSink(Share(share.url("Cobalt"), share.password), http).also { opened += it }
            val path = listOf("$takesParts.bin")
            // Nobody has probed: it asks for itself.
            assertEquals(PartAnswer.At(0), sink.ask(path, 3000))
            assertEquals(!takesParts, sink.probe().whole)
            assertEquals(PartAnswer.At(1000), sink.putPart(path, 0, data, 1000, 3000))
            assertEquals(PartAnswer.Stored, sink.putPart(path, 1000, data.copyOfRange(1000, 3000), 2000, 3000))
            assertArrayEquals(data, share.file("/Cobalt/$takesParts.bin"))
            val ranged = share.requests().any { it.path == "/Cobalt/$takesParts.bin" && it.contentRange != null && it.bodySize > 0 }
            assertEquals(takesParts, ranged)
            sink.delete(path)
            assertNull(share.file("/Cobalt/$takesParts.bin"))
        }
    }
}
