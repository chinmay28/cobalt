package io.cobalt.tv

import io.cobalt.stalker.Channel
import io.cobalt.stalker.MediaItem
import io.cobalt.stalker.MediaKind
import io.cobalt.stalker.MediaLibrary
import io.cobalt.stalker.MediaPage
import io.cobalt.stalker.MediaQuery
import io.cobalt.stalker.MediaSection
import io.cobalt.stalker.PortalError
import io.cobalt.stalker.PortalException
import io.cobalt.stalker.Stream
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SearchModelTest {

    private val channels = listOf(
        Channel("1", 1, "BBC One", "c"),
        Channel("2", 2, "Sky Sports News", "c"),
        Channel("3", 3, "News 24", "c"),
        Channel("11", 11, "Movies One", "c"),
    )

    private class FakeLibrary : MediaLibrary {
        val asked = mutableListOf<MediaQuery>()
        val failing = mutableSetOf<MediaSection>()

        override suspend fun categories(section: MediaSection) = Result.success(emptyList<io.cobalt.stalker.MediaCategory>())
        override suspend fun items(query: MediaQuery, page: Int): Result<MediaPage> {
            asked += query
            if (query.section in failing) return Result.failure(PortalException(PortalError.Http(500)))
            val item = MediaItem(query.section, "${query.section}-${query.search}", "${query.search} (${query.section.title})", "cmd", MediaKind.PLAYABLE, query)
            return Result.success(MediaPage(listOf(item), 1, 14))
        }
        override suspend fun mediaStream(item: MediaItem) = Result.success(Stream("http://x", emptyMap()))
        override suspend fun accountInfo() = Result.success(emptyList<Pair<String, String>>())
    }

    private fun TestScope.model(lib: FakeLibrary = FakeLibrary()) = SearchModel({ channels }, lib, this, pauseMillis = 500) to lib

    @Test
    fun `channels match at once, every word, any case, best first`() = runTest {
        val (m, _) = model()
        m.search("news")
        assertEquals(listOf("News 24", "Sky Sports News"), m.ui.value.channels.map { it.name })
        m.search("one  BBC")
        assertEquals(listOf("BBC One"), m.ui.value.channels.map { it.name })
    }

    @Test
    fun `a number finds its channel first`() = runTest {
        val (m, _) = model()
        m.search("11")
        assertEquals("Movies One", m.ui.value.channels.first().name)
    }

    @Test
    fun `the portal is asked once typing pauses, for films and series`() = runTest {
        val (m, lib) = model()
        m.search("ha")
        m.search("har")
        advanceTimeBy(400)
        m.search("harb")
        advanceTimeBy(499)
        runCurrent()
        assertTrue(lib.asked.isEmpty())
        advanceTimeBy(2)
        runCurrent()
        assertEquals(listOf(MediaSection.VOD, MediaSection.SERIES), lib.asked.map { it.section })
        assertEquals(setOf("harb"), lib.asked.map { it.search }.toSet())
        val ui = m.ui.value
        assertFalse(ui.loading)
        assertEquals(listOf("harb (Video club)"), ui.films.map { it.title })
        assertEquals(listOf("harb (Series)"), ui.series.map { it.title })
    }

    @Test
    fun `too short searches nothing`() = runTest {
        val (m, lib) = model()
        m.search(" n ")
        advanceTimeBy(1_000)
        assertFalse(m.ui.value.searched)
        assertTrue(m.ui.value.channels.isEmpty())
        assertTrue(lib.asked.isEmpty())
    }

    @Test
    fun `one module failing is no error, both is`() = runTest {
        val (m, lib) = model()
        lib.failing += MediaSection.SERIES
        m.search("news"); advanceTimeBy(600)
        assertNull(m.ui.value.error)
        assertEquals(1, m.ui.value.films.size)
        lib.failing += MediaSection.VOD
        m.search("newsy"); advanceTimeBy(600)
        assertEquals(PortalError.Http(500), m.ui.value.error)
    }

    @Test
    fun `nothing anywhere is empty`() = runTest {
        val (m, lib) = model()
        lib.failing += setOf(MediaSection.VOD, MediaSection.SERIES)
        m.search("zzz"); advanceTimeBy(600)
        assertTrue(m.ui.value.empty)
    }
}
