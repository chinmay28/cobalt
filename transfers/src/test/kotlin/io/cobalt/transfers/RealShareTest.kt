package io.cobalt.transfers

import io.cobalt.webdav.Share
import io.cobalt.webdav.WebDavClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random

/**
 * The same journeys against a SAND Harbor that is really running, to hold
 * the fake share to the real one. Skipped unless told where one is:
 *
 *     COBALT_SAND_URL=http://127.0.0.1:8123/dav/Cobalt-test/ \
 *     COBALT_SAND_PASSWORD=… ./gradlew :transfers:test --tests '*RealShareTest*'
 *
 * It writes under the folder named and removes what it wrote.
 */
class RealShareTest {
    private val url = System.getenv("COBALT_SAND_URL")
    private val password = System.getenv("COBALT_SAND_PASSWORD").orEmpty()
    private val portal = Portal()
    private val http = OkHttpClient()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val logs = CopyOnWriteArrayList<String>()

    @AfterEach
    fun stop() {
        scope.cancel()
        portal.close()
    }

    private fun job(id: String, kind: Kind, name: String, total: Long? = null, endsAt: Long? = null) = TransferJob(
        id = id, kind = kind, title = id, folder = "Journeys", profileId = "p",
        origin = if (kind == Kind.FILE) Origin.Media("vod", id, id, "cmd", "movie") else Origin.Live("7", 7, id, "cmd"),
        path = listOf("Journeys", "Season 1", name), total = total, createdAt = 1, endsAt = endsAt,
    )

    private fun read(share: Share, job: TransferJob): ByteArray {
        val request = Request.Builder().url(share.folder + job.path.joinToString("/"))
            .header("Authorization", Credentials.basic("cobalt", share.password)).build()
        return http.newCall(request).execute().use {
            assertEquals(200, it.code)
            it.body!!.bytes()
        }
    }

    @Test
    fun `files and a recording reach a real share as they were`() = runBlocking {
        assumeTrue(url != null, "COBALT_SAND_URL is not set")
        val share = Share(url!!, password)
        val client = WebDavClient(share, http)
        val info = client.probe()
        println("real share: a part may hold ${info.maxPartSize} bytes")
        assertTrue(info.maxPartSize >= 1 shl 20)

        val mib = 1 shl 20
        val known = Random(1).nextBytes(6 * mib + 12345)
        val unknown = Random(2).nextBytes(3 * mib + 7)
        val cut = Random(3).nextBytes(5 * mib)
        val channel = Random(4).nextBytes(8 * mib)
        portal.file("/known", known)
        portal.file("/unknown", unknown, length = false)
        portal.file("/cut", cut, cuts = 2)
        portal.file("/channel", channel, type = "video/mp2t", slow = 64L * 1024 to 20L, length = false)

        val jobs = listOf(
            job("known", Kind.FILE, "A film & its sequel (2019).mkv", total = known.size.toLong()),
            job("unknown", Kind.FILE, "No length.mkv"),
            job("cut", Kind.FILE, "Interrupted.mkv", total = cut.size.toLong()),
            job("channel", Kind.LIVE, "News.ts", endsAt = System.currentTimeMillis() + 2_500),
        )
        val manager = TransferManager(scope, MemoryTransferStore(), portal.links, { Place.Dav(share) }, http, log = { logs += it })
        manager.start()
        manager.enqueue(jobs)
        try {
            val ended = withTimeout(120_000) { manager.jobs.first { all -> all.none { it.active } } }
            ended.forEach { println("real share: ${it.id} ${it.state} ${it.sent} bytes ${it.error.orEmpty()}") }
            logs.forEach { println("real share log: $it") }
            assertTrue(ended.all { it.state == State.DONE }) { ended.joinToString("\n") }

            assertArrayEquals(known, read(share, jobs[0]))
            assertArrayEquals(unknown, read(share, jobs[1]))
            assertArrayEquals(cut, read(share, jobs[2]))
            val recorded = read(share, jobs[3])
            println("real share: the recording is ${recorded.size} bytes")
            assertTrue(recorded.size > mib)
            assertArrayEquals(channel.copyOf(recorded.size), recorded)

            // Asked for again, a file that is there is not sent again.
            val before = portal.linksGiven
            manager.enqueue(listOf(jobs[0].copy(id = "again")))
            val again = withTimeout(30_000) { manager.jobs.first { all -> all.none { it.active } } }.first { it.id == "again" }
            assertEquals(State.DONE, again.state)
            assertEquals(before, portal.linksGiven)
        } finally {
            jobs.forEach { runCatching { client.delete(it.path) } }
        }
    }
}
