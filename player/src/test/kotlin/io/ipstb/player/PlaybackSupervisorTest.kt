package io.ipstb.player

import io.ipstb.stalker.Channel
import io.ipstb.stalker.PortalError
import io.ipstb.stalker.PortalException
import io.ipstb.stalker.Stream
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackSupervisorTest {

    private val one = Channel("1", 1, "One", "c1")
    private val two = Channel("2", 2, "Two", "c2")

    /** A LiveTv stand-in that numbers each link, so a re-fetch is visible. */
    private class FakeSource : StreamSource {
        var next: (Channel) -> Result<Stream> = { Result.success(Stream("http://s/${it.id}/${++links}", emptyMap())) }
        var links = 0
        val asked = mutableListOf<String>()
        override suspend fun open(channel: Channel): Result<Stream> {
            asked += channel.id
            return next(channel)
        }
    }

    private class FakeSink : MediaSink {
        val loaded = mutableListOf<String>()
        var stops = 0
        override fun load(stream: Stream) { loaded += stream.url }
        override fun stop() { stops++ }
    }

    private val source = FakeSource()
    private val sink = FakeSink()

    private fun TestScope.supervisor() = PlaybackSupervisor(source, sink, this, RetryPolicy(maxRetries = 3, firstDelayMillis = 1_000))

    @Test
    fun `play fetches a link and loads it`() = runTest {
        val s = supervisor()
        s.play(one); runCurrent()
        assertEquals(listOf("http://s/1/1"), sink.loaded)
        assertEquals(PlaybackState.Opening(one), s.state.value)
        s.onPlaying()
        assertEquals(PlaybackState.Playing(one), s.state.value)
    }

    @Test
    fun `a player error re-fetches the link, with backoff`() = runTest {
        val s = supervisor()
        s.play(one); runCurrent()
        s.onPlayerError("boom"); runCurrent()
        assertEquals(PlaybackState.Retrying(one, 1, 3), s.state.value)
        advanceTimeBy(999); runCurrent()
        assertEquals(1, source.links)
        advanceTimeBy(1); runCurrent()
        assertEquals(listOf("http://s/1/1", "http://s/1/2"), sink.loaded)
    }

    @Test
    fun `three retries then failed`() = runTest {
        val s = supervisor()
        s.play(one); runCurrent()
        repeat(3) {
            s.onPlayerError("boom"); runCurrent()
            advanceTimeBy(10_000); runCurrent()
        }
        assertEquals(4, sink.loaded.size)
        s.onPlayerError("boom"); runCurrent()
        assertEquals(PlaybackState.Failed(one, FailReason.Player("boom")), s.state.value)
        assertEquals(4, source.asked.size)
    }

    @Test
    fun `playing again restores the retries`() = runTest {
        val s = supervisor()
        s.play(one); runCurrent()
        repeat(5) {
            s.onPlayerError("blip"); runCurrent()
            advanceTimeBy(10_000); runCurrent()
            s.onPlaying()
        }
        assertEquals(PlaybackState.Playing(one), s.state.value)
        assertEquals(6, sink.loaded.size)
    }

    @Test
    fun `the stream limit is not retried`() = runTest {
        source.next = { Result.failure(PortalException(PortalError.TooManyConnections)) }
        val s = supervisor()
        s.play(one); runCurrent()
        assertEquals(PlaybackState.Failed(one, FailReason.Portal(PortalError.TooManyConnections)), s.state.value)
        assertEquals(1, source.asked.size)
    }

    @Test
    fun `a failing link fetch is retried like a player error`() = runTest {
        var calls = 0
        source.next = {
            if (++calls < 3) Result.failure(PortalException(PortalError.Http(502))) else Result.success(Stream("http://ok", emptyMap()))
        }
        val s = supervisor()
        s.play(one)
        advanceTimeBy(10_000); runCurrent()
        assertEquals(listOf("http://ok"), sink.loaded)
        assertTrue(s.state.value is PlaybackState.Opening)
    }

    @Test
    fun `changing channel cancels the retry under way`() = runTest {
        val s = supervisor()
        s.play(one); runCurrent()
        s.onPlayerError("boom"); runCurrent()
        s.play(two); runCurrent()
        advanceTimeBy(10_000); runCurrent()
        assertEquals(listOf("1", "2"), source.asked)
        assertEquals(PlaybackState.Opening(two), s.state.value)
    }

    @Test
    fun `stop is idle and stops the sink`() = runTest {
        val s = supervisor()
        s.play(one); runCurrent()
        s.stop()
        assertEquals(PlaybackState.Idle, s.state.value)
        assertTrue(sink.stops > 0)
        s.onPlayerError("late"); runCurrent()
        assertEquals(PlaybackState.Idle, s.state.value)
    }
}
