package io.cobalt.player

import io.cobalt.stalker.Channel
import io.cobalt.stalker.MediaItem
import io.cobalt.stalker.MediaKind
import io.cobalt.stalker.MediaQuery
import io.cobalt.stalker.MediaSection
import io.cobalt.stalker.Playable
import io.cobalt.stalker.PortalError
import io.cobalt.stalker.PortalException
import io.cobalt.stalker.Stream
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
        var next: (Playable) -> Result<Stream> = { Result.success(Stream("http://s/${it.id}/${++links}", emptyMap())) }
        var links = 0
        val asked = mutableListOf<String>()
        override suspend fun open(item: Playable): Result<Stream> {
            asked += item.id
            return next(item)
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
    fun `reopen plays what is on again, from a fresh link`() = runTest {
        val s = supervisor()
        s.play(one); runCurrent(); s.onPlaying()
        s.reopen(); runCurrent()
        assertEquals(listOf("http://s/1/1", "http://s/1/2"), sink.loaded)
        assertEquals(PlaybackState.Opening(one), s.state.value)
    }

    @Test
    fun `reopen with nothing playing does nothing`() = runTest {
        val s = supervisor()
        s.reopen(); runCurrent()
        assertEquals(emptyList<String>(), sink.loaded)
        assertEquals(PlaybackState.Idle, s.state.value)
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

    private val film = MediaItem(MediaSection.VOD, "f1", "Film", "cmd", MediaKind.PLAYABLE, MediaQuery(MediaSection.VOD))

    @Test
    fun `a film that ends has ended, and is not fetched again`() = runTest {
        val sup = PlaybackSupervisor(source, sink, this)
        sup.play(film)
        runCurrent()
        sup.onPlaying()
        sup.onEnded()
        advanceTimeBy(60_000)
        assertEquals(PlaybackState.Ended(film), sup.state.value)
        assertEquals(listOf("f1"), source.asked)
        assertEquals(null, sup.item)
        assertEquals(film, sup.state.value.item)
    }

    @Test
    fun `a channel that ends has dropped, and is fetched again`() = runTest {
        val sup = PlaybackSupervisor(source, sink, this)
        sup.play(one)
        runCurrent()
        sup.onPlaying()
        sup.onEnded()
        advanceTimeBy(60_000)
        assertEquals(listOf("1", "1"), source.asked)
    }
}
