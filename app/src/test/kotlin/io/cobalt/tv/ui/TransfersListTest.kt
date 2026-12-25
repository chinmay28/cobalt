package io.cobalt.tv.ui

import io.cobalt.transfers.Kind
import io.cobalt.transfers.Origin
import io.cobalt.transfers.State
import io.cobalt.transfers.TransferJob
import org.junit.Assert.assertEquals
import org.junit.Test

class TransfersListTest {
    private fun job(id: String, state: State, speed: Long = 0, at: Long = 0, finished: Long? = null, kind: Kind = Kind.FILE) = TransferJob(
        id = id, kind = kind, title = id, folder = "Video club", profileId = "p",
        origin = Origin.Media("VOD", id, id, "cmd", "PLAYABLE"), path = listOf("Video club", "$id.mp4"),
        state = state, bytesPerSecond = speed, createdAt = at, finishedAt = finished,
    )

    @Test
    fun `under way first, then waiting in their order, then the rest newest first`() {
        val jobs = listOf(
            job("done-early", State.DONE, finished = 10),
            job("waiting-1", State.QUEUED, at = 1),
            job("running", State.RUNNING, at = 2),
            job("failed-late", State.FAILED, finished = 30),
            job("waiting-2", State.QUEUED, at = 3),
            job("storing", State.STORING, at = 4),
            job("cancelled", State.CANCELLED, finished = 20),
            job("paused", State.PAUSED, at = 5),
        )
        assertEquals(
            listOf("running", "storing", "waiting-1", "waiting-2", "paused", "failed-late", "cancelled", "done-early"),
            order(jobs).map { it.id },
        )
    }

    @Test
    fun `the summary counts what there is, and adds up the speeds of what is moving`() {
        assertEquals("Nothing under way", summary(emptyList()))
        assertEquals(
            "2 under way at 4.5 MB/s · 1 waiting · 1 saved · 1 failed",
            summary(
                listOf(
                    job("a", State.RUNNING, speed = 3L shl 20),
                    job("b", State.RUNNING, speed = 3L shl 19),
                    job("c", State.QUEUED),
                    job("d", State.DONE),
                    job("e", State.FAILED),
                    job("f", State.CANCELLED),
                ),
            ),
        )
        assertEquals("2 paused · 1 saved", summary(listOf(job("a", State.PAUSED), job("b", State.PAUSED), job("c", State.DONE))))
        // Nothing measured yet: no speed is claimed.
        assertEquals("1 under way · 2 waiting", summary(listOf(job("a", State.RUNNING), job("b", State.QUEUED), job("c", State.QUEUED))))
    }

    @Test
    fun `what there is to clear`() {
        assertEquals(Clears(finished = false, failed = false), clears(emptyList()))
        // What is waiting, under way or paused is not for clearing.
        assertEquals(
            Clears(finished = false, failed = false),
            clears(listOf(job("a", State.RUNNING), job("b", State.QUEUED), job("c", State.PAUSED))),
        )
        assertEquals(Clears(finished = true, failed = false), clears(listOf(job("a", State.DONE))))
        assertEquals(Clears(finished = true, failed = false), clears(listOf(job("a", State.CANCELLED))))
        // A failure that may be tried again stays at Clear finished, and goes with Clear failed.
        assertEquals(Clears(finished = false, failed = true), clears(listOf(job("a", State.FAILED))))
        // One that may not goes with either.
        assertEquals(Clears(finished = true, failed = true), clears(listOf(job("a", State.FAILED).copy(retryable = false))))
    }

    @Test
    fun `what can be done to the whole list`() {
        assertEquals(ForAll(pause = false, resume = false, cancel = false), forAll(emptyList()))
        // Files waiting or under way can be paused or cancelled.
        assertEquals(ForAll(pause = true, resume = false, cancel = true), forAll(listOf(job("a", State.RUNNING), job("b", State.QUEUED))))
        assertEquals(ForAll(pause = true, resume = false, cancel = true), forAll(listOf(job("a", State.STORING))))
        // Paused ones can be resumed, or cancelled all the same.
        assertEquals(ForAll(pause = false, resume = true, cancel = true), forAll(listOf(job("a", State.PAUSED))))
        assertEquals(ForAll(pause = true, resume = true, cancel = true), forAll(listOf(job("a", State.PAUSED), job("b", State.QUEUED))))
        // What is over is not counted, and nor is a recording: it is not a download.
        assertEquals(
            ForAll(pause = false, resume = false, cancel = false),
            forAll(
                listOf(
                    job("a", State.DONE),
                    job("b", State.FAILED),
                    job("c", State.CANCELLED),
                    job("d", State.RUNNING, kind = Kind.LIVE),
                    job("e", State.QUEUED, kind = Kind.LIVE),
                ),
            ),
        )
    }
}
