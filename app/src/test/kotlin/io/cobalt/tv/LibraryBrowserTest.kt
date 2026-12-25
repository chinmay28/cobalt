package io.cobalt.tv

import io.cobalt.stalker.MediaCategory
import io.cobalt.stalker.MediaItem
import io.cobalt.stalker.MediaKind
import io.cobalt.stalker.MediaLibrary
import io.cobalt.stalker.MediaPage
import io.cobalt.stalker.MediaQuery
import io.cobalt.stalker.MediaSection
import io.cobalt.stalker.PortalError
import io.cobalt.stalker.PortalException
import io.cobalt.stalker.Stream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryBrowserTest {

    /** Three films a page, [pages] pages; series 9 holds two seasons. */
    private class FakeLibrary(val pages: Int = 2) : MediaLibrary {
        val asked = mutableListOf<Pair<MediaQuery, Int>>()
        var gate: CompletableDeferred<Unit>? = null
        var failNext = false

        override suspend fun categories(section: MediaSection) =
            Result.success(listOf(MediaCategory("*", "All"), MediaCategory("5", "Drama")))

        override suspend fun items(query: MediaQuery, page: Int): Result<MediaPage> {
            asked += query to page
            gate?.await()
            if (failNext) {
                failNext = false
                return Result.failure(PortalException(PortalError.Http(500)))
            }
            if (query.movieId != null) {
                val seasons = (1..2).map { MediaItem(query.section, "9:$it", "Season $it", null, MediaKind.SEASON, query) }
                return Result.success(MediaPage(seasons, 2, 14))
            }
            if (page > pages) return Result.success(MediaPage(emptyList(), null, 3))
            val films = (1..3).map { n ->
                val id = "${query.categoryId}-$page-$n"
                MediaItem(query.section, id, "Film $id", "cmd $id", MediaKind.PLAYABLE, query)
            }
            return Result.success(MediaPage(films, null, 3))
        }

        override suspend fun mediaStream(item: MediaItem) = Result.success(Stream("http://x", emptyMap()))
        override suspend fun accountInfo() = Result.success(emptyList<Pair<String, String>>())
    }

    private fun TestScope.browser(lib: FakeLibrary = FakeLibrary()) = LibraryBrowser(lib, this) to lib

    @Test
    fun `opening a section loads its categories, then the first one`() = runTest {
        val (b, lib) = browser()
        b.open(MediaSection.VOD)
        runCurrent()
        val ui = b.ui.value!!
        assertEquals(2, ui.categories.size)
        assertEquals("*", ui.categoryId)
        assertEquals(listOf("All"), ui.path)
        assertEquals(3, ui.top.items.size)
        assertEquals(listOf(MediaQuery(MediaSection.VOD, categoryId = "*") to 1), lib.asked)
    }

    @Test
    fun `pages load one after another until one comes back empty`() = runTest {
        val (b, lib) = browser(FakeLibrary(pages = 2))
        b.open(MediaSection.VOD)
        runCurrent()
        b.loadMore(); runCurrent()
        assertEquals(6, b.ui.value!!.top.items.size)
        assertFalse(b.ui.value!!.top.done)
        b.loadMore(); runCurrent()
        assertTrue(b.ui.value!!.top.done)
        b.loadMore(); runCurrent()
        assertEquals(listOf(1, 2, 3), lib.asked.map { it.second })
    }

    @Test
    fun `a page is not asked for twice while loading`() = runTest {
        val (b, lib) = browser()
        lib.gate = CompletableDeferred()
        b.open(MediaSection.RADIO)
        runCurrent()
        b.loadMore(); b.loadMore()
        runCurrent()
        assertEquals(1, lib.asked.size)
        assertTrue(b.ui.value!!.top.loading)
        lib.gate!!.complete(Unit)
        runCurrent()
        assertFalse(b.ui.value!!.top.loading)
    }

    @Test
    fun `a section without categories lists at once`() = runTest {
        val (b, lib) = browser()
        b.open(MediaSection.RADIO)
        runCurrent()
        assertEquals(emptyList<MediaCategory>(), b.ui.value!!.categories)
        assertEquals(MediaQuery(MediaSection.RADIO), lib.asked.single().first)
    }

    @Test
    fun `changing category starts over, and an answer for the old one is dropped`() = runTest {
        val (b, lib) = browser()
        b.open(MediaSection.VOD)
        runCurrent()
        lib.gate = CompletableDeferred()
        b.loadMore()
        runCurrent()
        b.selectCategory("5")
        lib.gate!!.complete(Unit)
        runCurrent()
        val ui = b.ui.value!!
        assertEquals("5", ui.categoryId)
        assertEquals(listOf("Drama"), ui.path)
        assertTrue(ui.top.items.all { it.id.startsWith("5-1-") })
    }

    @Test
    fun `a film plays, a series opens, and Back returns to the list as it was`() = runTest {
        val (b, _) = browser()
        b.open(MediaSection.VOD)
        runCurrent()
        val film = b.ui.value!!.top.items[0]
        assertSame(film, b.activate(film))

        val series = MediaItem(MediaSection.VOD, "9", "Night Shift", null, MediaKind.SERIES, MediaQuery(MediaSection.VOD, categoryId = "*"))
        assertNull(b.activate(series))
        runCurrent()
        assertEquals(listOf("All", "Night Shift"), b.ui.value!!.path)
        assertEquals(listOf("Season 1", "Season 2"), b.ui.value!!.top.items.map { it.title })

        assertTrue(b.back())
        assertEquals(3, b.ui.value!!.top.items.size)
        assertFalse(b.back())
    }

    @Test
    fun `numbered episodes open without asking the portal`() = runTest {
        val (b, lib) = browser()
        b.open(MediaSection.VOD)
        runCurrent()
        val before = lib.asked.size
        val show = MediaItem(MediaSection.VOD, "3", "Show", "cmd", MediaKind.SERIES, MediaQuery(MediaSection.VOD), episodes = listOf(1, 2))
        b.activate(show)
        runCurrent()
        assertEquals(listOf("Episode 1", "Episode 2"), b.ui.value!!.top.items.map { it.title })
        assertEquals(before, lib.asked.size)
        assertTrue(b.ui.value!!.top.done)
    }

    @Test
    fun `a failed page says why, and retry asks again`() = runTest {
        val (b, lib) = browser()
        lib.failNext = true
        b.open(MediaSection.RADIO)
        runCurrent()
        assertEquals(PortalError.Http(500), b.ui.value!!.top.error)
        b.retry()
        runCurrent()
        assertNull(b.ui.value!!.top.error)
        assertEquals(3, b.ui.value!!.top.items.size)
    }

    @Test
    fun `a search opens the section at what the portal finds, and a series walks back up to it`() = runTest {
        val (b, lib) = browser()
        b.search(MediaSection.SERIES, "harbour")
        runCurrent()
        val ui = b.ui.value!!
        assertEquals(MediaSection.SERIES, ui.section)
        assertEquals(listOf("“harbour”"), ui.path)
        assertEquals("harbour", lib.asked.single().first.search)

        val series = MediaItem(MediaSection.SERIES, "9", "Harbour Lights", null, MediaKind.SERIES, ui.top.query)
        assertNull(b.activate(series))
        runCurrent()
        assertEquals(listOf("“harbour”", "Harbour Lights"), b.ui.value!!.path)
        assertTrue(b.back())
        assertEquals(listOf("“harbour”"), b.ui.value!!.path)
    }

    @Test
    fun `finding from inside a category lists that category's matches, and Back returns to the category`() = runTest {
        val (b, lib) = browser()
        b.open(MediaSection.VOD)
        runCurrent()
        b.selectCategory("5")
        runCurrent()
        val category = b.ui.value!!

        assertTrue(b.find("  night "))
        runCurrent()
        val ui = b.ui.value!!
        assertEquals(listOf("Drama", "“night”"), ui.path)
        assertTrue(ui.top.found)
        val (query, page) = lib.asked.last()
        assertEquals("night", query.search)
        assertEquals("5", query.categoryId)
        assertEquals(1, page)
        assertEquals(3, ui.top.items.size)
        assertEquals("Drama", ui.within)

        assertTrue(b.back())
        assertEquals(category, b.ui.value)
    }

    @Test
    fun `finding from a series looks through the category it was opened from`() = runTest {
        val (b, lib) = browser()
        b.open(MediaSection.VOD)
        runCurrent()
        b.selectCategory("5")
        runCurrent()
        b.activate(MediaItem(MediaSection.VOD, "9", "Harbour Lights", null, MediaKind.SERIES, b.ui.value!!.top.query))
        runCurrent()

        assertTrue(b.find("night"))
        runCurrent()
        assertEquals(listOf("Drama", "Harbour Lights", "“night”"), b.ui.value!!.path)
        assertEquals(MediaQuery(MediaSection.VOD, categoryId = "5", search = "night"), lib.asked.last().first)
    }

    @Test
    fun `finding in All, or where there are no categories, looks through the whole section`() = runTest {
        val (b, lib) = browser()
        b.open(MediaSection.VOD)
        runCurrent()
        assertEquals("Video club", b.ui.value!!.within)
        assertTrue(b.find("night"))
        runCurrent()
        assertEquals(MediaQuery(MediaSection.VOD, search = "night"), lib.asked.last().first)

        b.search(MediaSection.SERIES, "harbour")
        runCurrent()
        assertEquals("Series", b.ui.value!!.within)
        assertTrue(b.find("lights"))
        runCurrent()
        assertEquals(MediaQuery(MediaSection.SERIES, search = "lights"), lib.asked.last().first)
    }

    @Test
    fun `finding in a list of the app's own looks through it by title, and asks the portal nothing`() = runTest {
        val (b, lib) = browser()
        b.open(MediaSection.VOD)
        runCurrent()
        val left = b.ui.value!!.top.items
        b.showLocal("cobalt:continue", "Continue watching", left)
        val asked = lib.asked.size

        assertTrue(b.find("1-2"))
        runCurrent()
        val ui = b.ui.value!!
        assertEquals(listOf("Continue watching", "“1-2”"), ui.path)
        assertEquals("Continue watching", ui.within)
        assertEquals(listOf(left[1]), ui.top.items)
        assertTrue(ui.top.found && ui.top.done)
        assertEquals(asked, lib.asked.size)

        // Whatever the case, and again from what was found.
        assertTrue(b.find("FILM"))
        runCurrent()
        assertEquals(left, b.ui.value!!.top.items)
        assertEquals(listOf("Continue watching", "“FILM”"), b.ui.value!!.path)
        assertTrue(b.back())
        assertEquals(left, b.ui.value!!.top.items)
    }

    @Test
    fun `finding again from the results replaces them`() = runTest {
        val (b, _) = browser()
        b.open(MediaSection.VOD)
        runCurrent()
        b.find("night")
        runCurrent()
        b.find("harbour")
        runCurrent()
        assertEquals(listOf("All", "“harbour”"), b.ui.value!!.path)

        // From something opened out of the results, it goes on top: Back walks down through both.
        val series = MediaItem(MediaSection.VOD, "9", "Harbour Lights", null, MediaKind.SERIES, b.ui.value!!.top.query)
        b.activate(series)
        runCurrent()
        b.find("shift")
        runCurrent()
        assertEquals(listOf("All", "“harbour”", "Harbour Lights", "“shift”"), b.ui.value!!.path)
    }

    @Test
    fun `what was opened is the titles below the category or the search, and neither of those`() = runTest {
        val (b, _) = browser()
        b.open(MediaSection.VOD)
        runCurrent()
        b.selectCategory("5")
        runCurrent()
        assertEquals(emptyList<String>(), b.ui.value!!.opened)

        fun series() = MediaItem(MediaSection.VOD, "9", "Harbour Lights", null, MediaKind.SERIES, b.ui.value!!.top.query)
        b.activate(series())
        runCurrent()
        b.activate(b.ui.value!!.top.items.first())
        runCurrent()
        assertEquals(listOf("Drama", "Harbour Lights", "Season 1"), b.ui.value!!.path)
        assertEquals(listOf("Harbour Lights", "Season 1"), b.ui.value!!.opened)

        // Found from in there, the series is as deep as it was from the category: the search is no folder.
        b.find("harbour")
        runCurrent()
        assertEquals(emptyList<String>(), b.ui.value!!.opened)
        b.activate(series())
        runCurrent()
        assertEquals(listOf("Drama", "Harbour Lights", "Season 1", "“harbour”", "Harbour Lights"), b.ui.value!!.path)
        assertEquals(listOf("Harbour Lights"), b.ui.value!!.opened)

        // And the same from a search that is the whole of what is open.
        b.search(MediaSection.VOD, "harbour")
        runCurrent()
        assertEquals(emptyList<String>(), b.ui.value!!.opened)
        b.activate(series())
        runCurrent()
        assertEquals(listOf("Harbour Lights"), b.ui.value!!.opened)
    }

    @Test
    fun `a series found by searching is opened by itself, not by the search`() = runTest {
        val (b, lib) = browser()
        b.search(MediaSection.VOD, "harbour")
        runCurrent()
        b.activate(MediaItem(MediaSection.VOD, "9", "Harbour Lights", null, MediaKind.SERIES, b.ui.value!!.top.query))
        runCurrent()
        assertEquals(MediaQuery(MediaSection.VOD, movieId = "9"), lib.asked.last().first)
    }

    @Test
    fun `finding nothing to look for changes nothing`() = runTest {
        val (b, lib) = browser()
        assertFalse(b.find("night"))
        b.open(MediaSection.VOD)
        runCurrent()
        val before = b.ui.value
        val asked = lib.asked.size
        assertFalse(b.find("   "))
        runCurrent()
        assertEquals(before, b.ui.value)
        assertEquals(asked, lib.asked.size)
    }

    @Test
    fun `finding from a search opened elsewhere replaces its one list`() = runTest {
        val (b, _) = browser()
        b.search(MediaSection.SERIES, "harbour")
        runCurrent()
        assertTrue(b.find("lights"))
        runCurrent()
        assertEquals(listOf("“lights”"), b.ui.value!!.path)
        assertFalse(b.back())
    }

    @Test
    fun `a list of the app's own is shown whole, and nothing is asked for it`() = runTest {
        val (b, lib) = browser()
        b.open(MediaSection.VOD)
        runCurrent()
        val asked = lib.asked.size
        val left = b.ui.value!!.top.items.take(2)

        b.showLocal("cobalt:continue", "Continue watching", left)
        runCurrent()
        val ui = b.ui.value!!
        assertEquals("cobalt:continue", ui.categoryId)
        assertEquals(listOf("Continue watching"), ui.path)
        assertEquals(left, ui.top.items)
        assertTrue(ui.top.done)
        b.loadMore(); runCurrent()
        assertEquals(asked, lib.asked.size)

        // A portal's category takes over as any other would.
        b.selectCategory("5")
        runCurrent()
        assertEquals("5", b.ui.value!!.categoryId)
        assertEquals(3, b.ui.value!!.top.items.size)
    }

    @Test
    fun `the app's own list changing leaves what was opened from it open`() = runTest {
        val (b, _) = browser()
        b.open(MediaSection.VOD)
        runCurrent()
        val series = MediaItem(MediaSection.VOD, "9", "Night Shift", null, MediaKind.SERIES, MediaQuery(MediaSection.VOD, categoryId = "*"))
        val film = b.ui.value!!.top.items[0]
        b.showLocal("cobalt:continue", "Continue watching", listOf(series, film))
        assertNull(b.activate(series))
        runCurrent()
        assertEquals(listOf("Continue watching", "Night Shift"), b.ui.value!!.path)

        // One fewer left part-way, while the series is open.
        b.showLocal("cobalt:continue", "Continue watching", listOf(series))
        assertEquals(listOf("Continue watching", "Night Shift"), b.ui.value!!.path)
        assertEquals(listOf("Season 1", "Season 2"), b.ui.value!!.top.items.map { it.title })
        assertTrue(b.back())
        assertEquals(listOf(series), b.ui.value!!.top.items)
    }
}
