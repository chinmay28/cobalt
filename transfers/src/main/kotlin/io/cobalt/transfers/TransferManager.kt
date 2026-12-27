package io.cobalt.transfers

import io.cobalt.stalker.Stream
import io.cobalt.webdav.DavException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import io.cobalt.stalker.forOneTitle
import okhttp3.OkHttpClient
import java.util.concurrent.atomic.AtomicLong

/**
 * The queue of things being saved to the share, and the work of saving them.
 *
 * - Files go one at a time, oldest first: two at once would only share the
 *   same link. A recording starts the moment it is asked for, alongside,
 *   because a channel does not wait its turn.
 * - [jobs] is the truth about every job, and is written to [store] as it
 *   changes, so a new manager over the same store carries on where the last
 *   one stopped. How much of a file the share holds is asked of the share,
 *   not remembered.
 * - Every method returns at once and none throws; the work happens on
 *   [scope], and a job that cannot go on ends as [State.FAILED] with a line
 *   saying why.
 * - While a job runs, its [TransferJob.bytesPerSecond] is how fast bytes are
 *   moving now, said about once a second; it is 0 for a job that is
 *   waiting, paused, being stored or over. [TransferJob.sent] only ever counts what
 *   the share has said it holds.
 * - A file that is [State.PAUSED] is left where it is, on the share as in
 *   the list, until [resumeAll] has it wait its turn again; it is not
 *   [TransferJob.active], so nothing stays alive for it.
 * - [place] is read each time a job starts, so a change in Settings counts
 *   from the next job. [clock] is the wall clock, for when recordings end.
 * - [http] fetches from the portal's servers; [shareHttp] speaks to the share,
 *   which is at home however far the streams come.
 */
public class TransferManager internal constructor(
    private val scope: CoroutineScope,
    private val store: TransferStore,
    private val links: LinkSource,
    private val place: () -> Place?,
    private val http: OkHttpClient,
    private val clock: () -> Long,
    private val log: (String) -> Unit,
    private val timing: Timing,
    private val shareHttp: OkHttpClient = http,
) {
    public constructor(
        scope: CoroutineScope,
        store: TransferStore,
        links: LinkSource,
        place: () -> Place?,
        http: OkHttpClient,
        clock: () -> Long = System::currentTimeMillis,
        log: (String) -> Unit = {},
        shareHttp: OkHttpClient = http,
    ) : this(scope, store, links, place, http, clock, log, Timing(), shareHttp)

    private val lock = Any()
    private val list = MutableStateFlow<List<TransferJob>>(emptyList())
    private val busy = MutableStateFlow(false)
    private val workers = HashMap<String, Job>()
    private val recorders = HashMap<String, Recorder>()
    private val written = HashMap<String, Long>()
    private val dirty = Channel<Unit>(Channel.CONFLATED)
    private var started = false

    /** Every job, in the order they were asked for. */
    public val jobs: StateFlow<List<TransferJob>> = list.asStateFlow()

    /** Whether anything is waiting or under way: what the app must stay alive for. */
    public val active: StateFlow<Boolean> = busy.asStateFlow()

    /**
     * Reads the jobs the store holds and carries on with those that were
     * not finished. Reads the store on the calling thread, so that [jobs]
     * is right as soon as this returns. Calling it again does nothing.
     */
    public fun start() {
        synchronized(lock) {
            if (started) return
            started = true
            val kept = try {
                store.load()
            } catch (e: Exception) {
                log("reading the saved jobs: ${e.message}")
                emptyList()
            }
            // Whatever was under way when the last process died is waiting again.
            val waiting = kept.map { if (it.active) it.copy(state = State.QUEUED, bytesPerSecond = 0) else it }
            set(waiting + list.value.filter { added -> waiting.none { it.id == added.id } })
        }
        scope.launch(Dispatchers.IO) {
            for (signal in dirty) {
                try {
                    store.save(list.value)
                } catch (e: Exception) {
                    log("saving the jobs: ${e.message}")
                }
            }
        }
        schedule()
    }

    /** Adds [jobs] to the queue. One whose id is already there is left out. */
    public fun enqueue(jobs: List<TransferJob>) {
        change { now ->
            val fresh = jobs.distinctBy { it.id }.filter { job -> now.none { it.id == job.id } }
            if (fresh.isEmpty()) now else now + fresh.map { it.copy(state = State.QUEUED) }
        }
        schedule()
    }

    /**
     * Stops a job that is waiting, under way or paused, and has the share
     * drop what it holds of it. The job stays in the list as [State.CANCELLED].
     */
    public fun cancel(id: String) {
        cancelWhere { it.id == id }
    }

    /**
     * Cancels every file that is waiting, under way or paused, as [cancel]
     * would each, and all at once: none of those waiting is started on the
     * way. Recordings are left alone: one is cancelled, or stopped and kept,
     * by name.
     */
    public fun cancelAll() {
        cancelWhere { it.kind == Kind.FILE }
    }

    /** Cancels the jobs [which] says to, of those that can be. */
    private fun cancelWhere(which: (TransferJob) -> Boolean) {
        val stop = ArrayList<Job>()
        val drop = ArrayList<TransferJob>()
        synchronized(lock) {
            val going = list.value.filter { it.open && which(it) }
            if (going.isEmpty()) return
            val ids = going.mapTo(HashSet()) { it.id }
            val now = clock()
            for (job in going) {
                val worker = workers[job.id]
                // The worker tidies the share as it stops, before the next job can start.
                if (worker != null) stop += worker else if (job.sent > 0) drop += job
            }
            set(list.value.map { if (it.id in ids) it.copy(state = State.CANCELLED, finishedAt = now, bytesPerSecond = 0) else it })
            dirty.trySend(Unit)
        }
        stop.forEach { it.cancel() }
        if (drop.isNotEmpty()) scope.launch { drop.forEach { discard(it) } }
    }

    /**
     * Sets every file that is waiting or under way aside as [State.PAUSED].
     * The one under way stops where it is, and the share keeps what it holds
     * of it, so [resumeAll] carries on from there. Recordings are left alone:
     * a channel does not wait. A file added afterwards is not paused, and
     * goes ahead.
     */
    public fun pauseAll() {
        val stop = ArrayList<Job>()
        synchronized(lock) {
            val going = list.value.filter { it.kind == Kind.FILE && it.active }
            if (going.isEmpty()) return
            val ids = going.mapTo(HashSet()) { it.id }
            ids.forEach { id ->
                written.remove(id)
                workers[id]?.let { stop += it }
            }
            set(list.value.map { if (it.id in ids) it.copy(state = State.PAUSED, bytesPerSecond = 0) else it })
            dirty.trySend(Unit)
        }
        stop.forEach { it.cancel() }
    }

    /** Has every paused job wait its turn again, each carrying on from what the share holds of it. */
    public fun resumeAll() {
        change { now -> now.map { if (it.state == State.PAUSED) it.copy(state = State.QUEUED) else it } }
        schedule()
    }

    /**
     * Ends a recording now, as if its time were up, and keeps what was
     * recorded: the share stores it and the job ends as [State.DONE]. For
     * anything with nothing to keep — a file, or a recording that has not
     * begun — this is [cancel].
     */
    public fun stop(id: String) {
        val recorder: Recorder?
        synchronized(lock) {
            val job = list.value.firstOrNull { it.id == id && it.active } ?: return
            val keeps = job.kind == Kind.LIVE && (job.state != State.QUEUED || job.sent > 0)
            if (!keeps) {
                cancel(id)
                return
            }
            val now = clock()
            if (job.endsAt != null && job.endsAt <= now) return
            set(list.value.map { if (it.id == id) it.copy(endsAt = now) else it })
            dirty.trySend(Unit)
            recorder = recorders[id]
            recorder?.endsAt?.set(now)
        }
        recorder?.wake?.invoke()
    }

    /**
     * Queues a job that failed or was cancelled again. It carries on from what
     * the share still holds. One that is not [TransferJob.retryable] is left
     * as it is: it would only fail the same way.
     */
    public fun retry(id: String) {
        edit(id) {
            if (it.state != State.FAILED && it.state != State.CANCELLED || !it.retryable) return@edit null
            it.copy(state = State.QUEUED, error = null, finishedAt = null, bytesPerSecond = 0)
        }
        schedule()
    }

    /** Takes a job that is over off the list. Cancel one that is waiting, under way or paused, first. */
    public fun remove(id: String) {
        change { now -> now.filterNot { it.id == id && !it.open } }
    }

    /**
     * Takes the jobs that are done or were cancelled off the list, and those
     * that failed and are not [TransferJob.retryable]. Other failed ones
     * stay, to be tried again or removed.
     */
    public fun clearFinished() {
        change { now -> now.filterNot { it.state == State.DONE || it.state == State.CANCELLED || it.state == State.FAILED && !it.retryable } }
    }

    /**
     * Takes every job that failed off the list, those that could be tried
     * again among them. What is done, cancelled, waiting or under way stays.
     */
    public fun clearFailed() {
        change { now -> now.filterNot { it.state == State.FAILED } }
    }

    // ---------------------------------------------------------------------

    /** Must hold [lock]. */
    private fun set(next: List<TransferJob>) {
        list.value = next
        busy.value = next.any { it.active }
    }

    private fun change(block: (List<TransferJob>) -> List<TransferJob>) {
        synchronized(lock) {
            val before = list.value
            val next = block(before)
            if (next == before) return
            set(next)
            dirty.trySend(Unit)
        }
    }

    /** Changes one job; [block] returns null to leave it. */
    private fun edit(id: String, block: (TransferJob) -> TransferJob?) {
        change { now -> now.map { if (it.id == id) block(it) ?: it else it } }
    }

    /** Starts whatever may start now: every waiting recording, and the oldest waiting file if none is under way. */
    private fun schedule() {
        synchronized(lock) {
            while (scope.isActive) {
                val now = list.value
                val next = now.firstOrNull { it.kind == Kind.LIVE && it.state == State.QUEUED && it.id !in workers }
                    ?: now.takeIf { all -> all.none { it.kind == Kind.FILE && it.id in workers } }
                        ?.filter { it.kind == Kind.FILE && it.state == State.QUEUED }
                        ?.minByOrNull { it.createdAt }
                    ?: return
                set(now.map { if (it.id == next.id) it.copy(state = State.RUNNING, error = null, finishedAt = null) else it })
                dirty.trySend(Unit)
                val worker = scope.launch(start = CoroutineStart.LAZY) { work(next.id) }
                workers[next.id] = worker
                worker.invokeOnCompletion {
                    synchronized(lock) { if (workers[next.id] === worker) workers.remove(next.id) }
                    schedule()
                }
                worker.start()
            }
        }
    }

    /** A recording under way: when it ends, which [stop] may bring forward, and how to have it notice. */
    private class Recorder(val endsAt: AtomicLong, val wake: () -> Unit)

    /** One job, start to finish. Never throws but for cancellation. */
    private suspend fun work(id: String) {
        val job = list.value.firstOrNull { it.id == id } ?: return
        val to = place()
        try {
            if (to == null) throw TransferFailed("There is nowhere to save to. Choose where in Settings.")
            val meter = Meter()
            val fetch = Fetch(http.forOneTitle(), meter::read)
            val link: suspend () -> Stream = { links.link(job) }
            val endsAt = AtomicLong(0)
            val source = when (job.kind) {
                Kind.FILE -> FileSource(fetch, link, timing, log)
                Kind.LIVE -> LiveSource(fetch, link, endsAt::get, clock, timing, log).also { live ->
                    // Read and made known together, so that a stop falls on one side or the other.
                    synchronized(lock) {
                        endsAt.set(list.value.firstOrNull { it.id == id }?.endsAt ?: 0)
                        recorders[id] = Recorder(endsAt, live::wake)
                    }
                }
            }
            val into = to.open(shareHttp)
            val length = try {
                Transfer(job, into, source, timing, clock, endsAt::get, meter, log, { speed(id, it) }) {
                    progress(id, it)
                }.run()
            } finally {
                synchronized(lock) { recorders.remove(id) }
                source.close()
                into.close()
            }
            end(id) { it.copy(state = State.DONE, sent = length, total = length, error = null) }
        } catch (e: CancellationException) {
            // Cancelled by hand, the share is told to drop it. Stopped with the
            // app, it is left as it is, to be carried on with next time.
            if (to != null && list.value.any { it.id == id && it.state == State.CANCELLED }) {
                withContext(NonCancellable) { discard(job) }
            }
            throw e
        } catch (e: TransferFailed) {
            end(id) { it.copy(state = State.FAILED, error = e.message, retryable = e.again) }
        } catch (e: DavException) {
            end(id) { it.copy(state = State.FAILED, error = e.error.message(to?.name.orEmpty())) }
        } catch (e: Throwable) {
            log("job $id: $e")
            end(id) { it.copy(state = State.FAILED, error = "Something went wrong: ${e.message ?: e::class.simpleName}") }
        }
    }

    /** Has the share drop what it holds of [job]. Best effort: an upload nobody asks after is dropped there in time. */
    private suspend fun discard(job: TransferJob) {
        val into = (place() ?: return).open(shareHttp)
        try {
            withTimeoutOrNull(DISCARD_WITHIN) { into.delete(job.path) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("dropping ${job.title} from the share: ${e.message}")
        } finally {
            into.close()
        }
    }

    /** Takes in a running job's progress. Written down at once when the state changes, else now and then. */
    private fun progress(id: String, to: Progress) {
        synchronized(lock) {
            val before = list.value.firstOrNull { it.id == id } ?: return
            if (before.state != State.RUNNING && before.state != State.STORING) return
            val after = before.copy(state = to.state, sent = to.sent, total = to.total, cursor = to.cursor, bytesPerSecond = to.bytesPerSecond)
            if (after == before) return
            set(list.value.map { if (it.id == id) after else it })
            val at = now()
            if (after.state != before.state || at - (written[id] ?: 0) >= timing.checkpointEvery) {
                written[id] = at
                dirty.trySend(Unit)
            }
        }
    }

    /** Takes in how fast a running job is going. Shown, and not written down: it is stale as soon as it is said. */
    private fun speed(id: String, bytesPerSecond: Long) {
        synchronized(lock) {
            val before = list.value.firstOrNull { it.id == id } ?: return
            if (before.state != State.RUNNING || before.bytesPerSecond == bytesPerSecond) return
            set(list.value.map { if (it.id == id) it.copy(bytesPerSecond = bytesPerSecond) else it })
        }
    }

    /** Ends a job that is still under way; one cancelled meanwhile stays cancelled. */
    private fun end(id: String, block: (TransferJob) -> TransferJob) {
        edit(id) {
            if (it.state != State.RUNNING && it.state != State.STORING) return@edit null
            block(it).copy(finishedAt = clock(), bytesPerSecond = 0)
        }
    }

    private companion object {
        const val DISCARD_WITHIN = 10_000L
    }
}
