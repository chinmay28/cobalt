package io.cobalt.transfers

import io.cobalt.webdav.Share
import io.cobalt.webdav.fake.FakeShare
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord
import java.util.logging.Logger
import kotlin.random.Random

/**
 * OkHttp says so, in its log, when a response is dropped without being
 * closed. Nothing here may make it say so: a leaked response is a
 * connection the portal or the share goes on holding open.
 */
class LeakTest {
    private val share = FakeShare().apply { maxPartSize = 64L * 1024 }
    private val portal = Portal()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val leaks = CopyOnWriteArrayList<String>()
    private val logger = Logger.getLogger(OkHttpClient::class.java.name)
    private val handler = object : Handler() {
        override fun publish(record: LogRecord) {
            if (!record.message.orEmpty().contains("leaked")) return
            // At FINE the record carries where the leaked call was made.
            val where = record.thrown?.stackTrace.orEmpty().filter { it.className.startsWith("io.cobalt") }.take(6)
            leaks += record.message.substringBefore(" To see") + where.joinToString("") { "\n    at $it" }
        }

        override fun flush() = Unit
        override fun close() = Unit
    }

    // A pool that looks its connections over every few milliseconds, which is when a leak is noticed.
    private val http = OkHttpClient.Builder().connectionPool(ConnectionPool(5, 30, TimeUnit.MILLISECONDS)).build()

    private val level = logger.level

    init {
        logger.level = Level.FINE
        logger.addHandler(handler)
    }

    @AfterEach
    fun stop() {
        logger.removeHandler(handler)
        logger.level = level
        scope.cancel()
        share.close()
        portal.close()
    }

    private fun film(id: String, total: Long? = null) = TransferJob(
        id = id, kind = Kind.FILE, title = id, folder = "f", profileId = "p",
        origin = Origin.Media("vod", id, id, "cmd", "movie"), path = listOf("f", "$id.mkv"), total = total, createdAt = 1,
    )

    /** Lets the collector run and the pool look, a few times over. */
    private fun settle() {
        repeat(8) {
            System.gc()
            Thread.sleep(60)
            // Any request has the pool look its connections over.
            runCatching { http.newCall(Request.Builder().url(portal.server.url("/ping")).build()).execute().close() }
        }
    }

    @Test
    fun `no response is left open, whatever becomes of the request`() = runBlocking {
        val bytes = Random(1).nextBytes(640 * 1024)
        portal.file("/film", bytes)
        portal.file("/slow", bytes, slow = 16L * 1024 to 20L)
        portal.file("/cut", bytes, cuts = 2)
        portal.route("/refused") { MockResponse().setResponseCode(403).setBody("no") }
        portal.text("/list", "#EXTM3U\n#EXTINF:4,\nfilm\n#EXT-X-ENDLIST\n")
        portal.route("/ping") { MockResponse() }
        val probe = SourceProbe(http)

        // Looked at and hung up on, in every way a look can end.
        repeat(5) {
            probe.probe(portal.link("/film"))
            probe.probe(portal.link("/slow"))
            probe.probe(portal.link("/list"))
            runCatching { probe.probe(portal.link("/refused")) }
        }
        // Given up on at every moment from before the request to after the answer.
        repeat(60) { round ->
            val looking = scope.launch { probe.probe(portal.link(if (round % 2 == 0) "/film" else "/slow")) }
            delay(round % 12L)
            looking.cancelAndJoin()
        }

        // Saved, cut off, refused and cancelled.
        val timing = Timing(backoff = { 5 }, sourceFailures = 3, storingPoll = 20, checkpointEvery = 0)
        val manager = TransferManager(scope, MemoryTransferStore(), portal.links, { Place.Dav(Share(share.url("Cobalt"), share.password)) }, http, System::currentTimeMillis, {}, timing)
        manager.start()
        manager.enqueue(listOf(film("film", bytes.size.toLong()), film("cut", bytes.size.toLong()), film("refused"), film("list"), film("slow")))
        withTimeout(20_000) { manager.jobs.first { all -> all.first { it.id == "slow" }.sent > 0 } }
        manager.cancel("slow")
        withTimeout(20_000) { manager.jobs.first { all -> all.none { it.active } } }
        assertEquals(
            listOf(State.DONE, State.DONE, State.FAILED, State.DONE, State.CANCELLED),
            manager.jobs.value.map { it.state },
        )

        settle()
        assertEquals(emptyList<String>(), leaks.toList())
    }
}
