package io.cobalt.transfers

import io.cobalt.webdav.DavError
import io.cobalt.webdav.DavException
import io.cobalt.webdav.PartAnswer
import io.cobalt.webdav.WebDavClient
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** How far a job has got, as its transfer tells it. */
internal data class Progress(val state: State, val sent: Long, val total: Long?, val cursor: String?, val bytesPerSecond: Long)

/**
 * One job, from wherever the share has it to stored: read a part from the
 * source, send it, and go by what the share answers.
 *
 * The share is the one that knows how much of the file it holds. Nothing
 * here trusts its own count over the share's answer, which is what makes an
 * interrupted part, a restarted app and a share that forgot all the same
 * case: ask, and carry on from there.
 *
 * [run] returns the file's length once it is stored, and otherwise throws:
 * [TransferFailed] or [DavException] for a job that cannot go on,
 * CancellationException when cancelled. [endsAt] is when a recording stops,
 * asked each time since it can be brought forward. [meter] is told of the
 * bytes as they move, and [speed] what it makes of them, about once a
 * second while the job runs.
 */
internal class Transfer(
    private val job: TransferJob,
    private val client: WebDavClient,
    private val source: Source,
    private val timing: Timing,
    private val clock: () -> Long,
    private val endsAt: () -> Long,
    private val meter: Meter,
    private val log: (String) -> Unit,
    private val speed: (Long) -> Unit,
    private val report: (Progress) -> Unit,
) {
    private val live = job.kind == Kind.LIVE
    private val path = job.path
    private var sent = job.sent
    private var total = job.total.takeIf { !live }
    private var cursor = job.cursor
    /** What the last parts managed end to end: what the next part's size goes by. */
    private var pace: Long? = null

    /** Set once the share turned out to hold the file already, at this path and length, before this job sent any of it. */
    var skipped: Boolean = false
        private set

    /** The share lost a file that was all there. Thrown to begin it again. */
    private class Lost : Exception()

    private sealed interface Sent {
        data class Landed(val at: Long) : Sent
        data class Moved(val at: Long) : Sent
        data object Stored : Sent
        data object Dropped : Sent
    }

    suspend fun run(): Long = coroutineScope {
        // The speed is said as it is, between parts as well as at them: a
        // part can take longer than anyone waits to see a number.
        val ticker = launch {
            while (true) {
                delay(timing.speedEvery)
                speed(meter.rate())
            }
        }
        try {
            untilStored()
        } finally {
            ticker.cancel()
        }
    }

    private suspend fun untilStored(): Long {
        var restarts = 0
        while (true) {
            try {
                return once()
            } catch (e: Lost) {
                if (live) throw TransferFailed("SAND lost the recording before it was stored")
                if (++restarts > timing.restarts) throw TransferFailed("SAND kept losing the file before it was stored")
                log("the share lost the file; beginning it again")
            }
        }
    }

    private suspend fun once(): Long {
        val info = patiently { client.probe() }
        patiently { client.mkdirs(path.dropLast(1)) }

        // Where the share is. Asked with the length, a file that is already
        // stored says so, and one that is all there gets stored.
        //
        // A job that replaces what is there asks without the length, until
        // it has sent something itself: the share then says only how much of
        // this upload it holds, and a file stored there before is no answer.
        val first = total.takeUnless { job.replace && sent == 0L }
        val asked = patiently { client.ask(path, first) }
        if (asked is PartAnswer.Stored) {
            // Stored with nothing sent: it was there before this job began.
            skipped = sent == 0L
            return total ?: sent
        }
        var at = (asked as PartAnswer.At).offset

        if (live) {
            if (clock() >= endsAt()) {
                // The time passed while the app was away. What reached the share is the recording.
                if (at == 0L) throw TransferFailed("The recording time has passed")
                return finish(at)
            }
            source.start(at, null)
        } else {
            if (total != null && at == total) return finish(at)
            // The source's note is only good for the place it was made at.
            at = source.start(at, cursor.takeIf { at == sent })
            val known = total
            total = source.total
            // A different length is a different file: none of the old one is any use.
            if (at > 0 && known != null && total != null && known != total) at = source.start(0, null)
            // A length nobody knew when the share was first asked is known now
            // the source has opened. Ask again with it, before a byte is sent:
            // a file the share already holds at that length is not sent again.
            val learnt = total
            if (known == null && learnt != null && at == 0L && sent == 0L && !job.replace) {
                if (patiently { client.ask(path, learnt) } is PartAnswer.Stored) {
                    skipped = true
                    return learnt
                }
            }
        }
        landed(at, State.RUNNING)

        var buffer = ByteArray(0)
        var moves = 0
        while (true) {
            val size = PartSize.choose(total, pace, info.maxPartSize)
            if (buffer.size < size) buffer = ByteArray(size)
            val began = now()
            meter.reading()
            val fill = try {
                source.fill(buffer, size)
            } finally {
                meter.idle()
            }
            val after = source.cursor
            if (fill.count > 0) {
                meter.sending()
                val answer = try {
                    send(sent, buffer, fill.count)
                } finally {
                    meter.idle()
                }
                when (answer) {
                    is Sent.Landed -> {
                        moves = 0
                        measure(fill.count, now() - began)
                        cursor = after
                        landed(answer.at, State.RUNNING)
                    }
                    is Sent.Stored -> return sent + fill.count
                    is Sent.Dropped -> log("a part of the recording could not be sent, and was dropped")
                    is Sent.Moved -> {
                        if (total != null && answer.at == total) return finish(answer.at)
                        if (++moves > timing.restarts) throw TransferFailed("SAND kept losing its place in the file")
                        log("the share is at ${answer.at}, not $sent; going there")
                        cursor = null
                        landed(source.start(answer.at, null), State.RUNNING)
                        continue
                    }
                }
            }
            if (fill.ended) return finish(total ?: sent)
        }
    }

    /**
     * Sends one part until the share has it, and says what became of it.
     * A part the share did not keep is sent again from the same bytes; a
     * part whose answer was lost is asked after before it is sent again.
     */
    private suspend fun send(from: Long, bytes: ByteArray, length: Int): Sent {
        var start = from
        var tries = 0
        var madeFolder = false
        val began = now()
        val patience = if (live) timing.livePartPatience else timing.sinkPatience
        while (true) {
            var asked = false
            val answer = try {
                client.putPart(path, start, bytes, length, total, meter::sent)
            } catch (e: DavException) {
                if (e.error == DavError.NoFolder && !madeFolder) {
                    madeFolder = true
                    client.mkdirs(path.dropLast(1))
                    continue
                }
                if (!e.error.passing) throw e
                if (now() - began >= patience) {
                    if (live) return Sent.Dropped
                    throw e
                }
                log("sending a part: ${e.error}")
                delay(timing.backoff(tries++))
                try {
                    asked = true
                    client.ask(path, total)
                } catch (again: DavException) {
                    if (!again.error.passing) throw again
                    continue
                }
            }
            when (answer) {
                is PartAnswer.Stored -> return Sent.Stored
                is PartAnswer.At -> when (answer.offset) {
                    start + length -> return Sent.Landed(answer.offset)
                    start -> if (!asked) {
                        // The share took the part and threw it away: it did not arrive whole.
                        if (now() - began >= patience) {
                            if (live) return Sent.Dropped
                            throw TransferFailed("SAND kept discarding what was sent to it")
                        }
                        delay(timing.backoff(tries++))
                    }
                    // A channel's bytes go wherever the file has got to; a file's own must match.
                    else -> if (live) start = answer.offset else return Sent.Moved(answer.offset)
                }
            }
        }
    }

    /**
     * Every byte has been sent: asks the share to store the file, and waits
     * until it has. Returns the file's length.
     */
    private suspend fun finish(length: Long): Long {
        if (length == 0L) {
            throw TransferFailed(if (live) "The channel sent nothing to record" else "The portal sent an empty file")
        }
        var failures = 0
        var tries = 0
        var began = now()
        while (true) {
            val answer = try {
                client.ask(path, length)
            } catch (e: DavException) {
                when {
                    // The share has the bytes and could not put them away; asking again has it try again.
                    e.error is DavError.StoreFailed -> if (++failures >= timing.storeTries) throw e
                    !e.error.passing || now() - began >= timing.sinkPatience -> throw e
                }
                log("storing: ${e.error}")
                delay(if (e.error is DavError.StoreFailed) timing.storingPoll else timing.backoff(tries++))
                continue
            }
            tries = 0
            began = now()
            when {
                answer is PartAnswer.Stored -> return length
                (answer as PartAnswer.At).offset == length -> {
                    sent = length
                    report(Progress(State.STORING, sent, total ?: length, cursor, 0))
                    delay(timing.storingPoll)
                }
                else -> throw Lost()
            }
        }
    }

    private fun landed(at: Long, state: State) {
        sent = at
        report(Progress(state, sent, total, cursor, meter.rate()))
    }

    /** Folds a part's speed into the running measure: recent parts count for more, one odd part for little. */
    private fun measure(bytes: Int, millis: Long) {
        val now = bytes * 1000L / millis.coerceAtLeast(1)
        pace = pace?.let { (it * 7 + now * 3) / 10 } ?: now
    }

    /** Does something the share may be briefly unable to do, until it does or patience runs out. */
    private suspend fun <T> patiently(block: suspend () -> T): T {
        var tries = 0
        val began = now()
        while (true) {
            try {
                return block()
            } catch (e: DavException) {
                if (!e.error.passing || now() - began >= timing.sinkPatience) throw e
                log("asking the share: ${e.error}")
                delay(timing.backoff(tries++))
            }
        }
    }
}
