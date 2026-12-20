package io.cobalt.catalog

import io.cobalt.stalker.LiveTv
import io.cobalt.stalker.Programme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

/**
 * Now and next for each channel, fetched lazily as channels come into view.
 *
 * - An answer is kept for [ttlMillis] (15 minutes), or until the programme it
 *   calls "now" has ended, whichever is sooner.
 * - A failure is kept for [failureTtlMillis], so a portal without a guide is
 *   not asked about every channel on every scroll.
 * - At most [maxConcurrent] requests run at once, each at least
 *   [spacingMillis] after the last began, so scrolling fast does not hammer
 *   the portal.
 * - Callers asking about the same channel at once share one request.
 */
public class EpgRepository(
    private val liveTv: LiveTv,
    private val clock: Clock = Clock.System,
    private val ttlMillis: Long = 15 * 60 * 1000L,
    private val failureTtlMillis: Long = 60 * 1000L,
    maxConcurrent: Int = 2,
    private val spacingMillis: Long = 150,
) {
    private class Entry(val programmes: List<Programme>, val expires: Long)

    private val lock = Mutex()
    private val cache = HashMap<String, Entry>()
    private val inFlight = HashMap<String, CompletableDeferred<List<Programme>>>()
    private val permits = Semaphore(maxConcurrent)
    private val pacing = Mutex()

    /** The cached answer for [channelId], if it is still good; never fetches. */
    public suspend fun peek(channelId: String): List<Programme>? = lock.withLock { fresh(channelId) }

    /** Now and next for [channelId]: empty when the portal has no guide or fails. */
    public suspend fun nowNext(channelId: String): List<Programme> {
        val (mine, waiting) = lock.withLock {
            fresh(channelId)?.let { return it }
            inFlight[channelId]?.let { return@withLock null to it }
            val d = CompletableDeferred<List<Programme>>()
            inFlight[channelId] = d
            d to d
        }
        if (mine == null) return waiting.await()
        try {
            val result = fetch(channelId)
            mine.complete(result)
            return result
        } catch (e: Throwable) {
            mine.completeExceptionally(e)
            throw e
        } finally {
            lock.withLock { inFlight.remove(channelId) }
        }
    }

    /** Forgets everything; for a profile switch. */
    public suspend fun clear(): Unit = lock.withLock { cache.clear() }

    private suspend fun fetch(channelId: String): List<Programme> = permits.withPermit {
        pacing.withLock { delay(spacingMillis) }
        val result = liveTv.shortEpg(channelId)
        val now = clock.now()
        val programmes = result.getOrNull()?.filter { it.endMillis > now }.orEmpty()
        val expires = if (result.isFailure) {
            now + failureTtlMillis
        } else {
            minOf(now + ttlMillis, programmes.firstOrNull()?.endMillis ?: Long.MAX_VALUE)
        }
        lock.withLock { cache[channelId] = Entry(programmes, expires) }
        programmes
    }

    private fun fresh(channelId: String): List<Programme>? {
        val entry = cache[channelId] ?: return null
        val now = clock.now()
        if (now >= entry.expires) {
            cache.remove(channelId)
            return null
        }
        return entry.programmes.filter { it.endMillis > now }
    }
}
