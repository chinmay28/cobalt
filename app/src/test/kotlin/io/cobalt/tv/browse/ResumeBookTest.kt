package io.cobalt.tv.browse

import io.cobalt.stalker.MediaItem
import io.cobalt.stalker.MediaKind
import io.cobalt.stalker.MediaQuery
import io.cobalt.stalker.MediaSection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResumeBookTest {

    private val store = MemoryKeyValue()
    private val hour = 60 * 60 * 1000L

    private fun film(id: String) = MediaItem(
        MediaSection.VOD, id, "Film $id", "cmd $id", MediaKind.PLAYABLE, MediaQuery(MediaSection.VOD, categoryId = "7"),
        description = "About $id", year = "2019", poster = "http://p/$id.jpg", rating = "7.1", duration = "104 min",
        genres = "Drama", people = "A. Person",
    )

    private fun episode(n: Int) = MediaItem(
        MediaSection.SERIES, "s1-e$n", "Episode $n", "ep", MediaKind.EPISODE,
        MediaQuery(MediaSection.SERIES, categoryId = "3", movieId = "90", seasonId = "90:1"), episode = n,
    )

    @Test
    fun `leaving a film part-way keeps where, newest first`() {
        val book = ResumeBook(store)
        book.left("p1", film("a"), 20 * 60_000L, 2 * hour, now = 1)
        book.left("p1", film("b"), 5 * 60_000L, hour, now = 2)
        assertEquals(listOf("b", "a"), book.entries("p1").value.map { it.item.id })
        assertEquals(20 * 60_000L, book.position("p1", "a"))
        assertEquals(1f / 6, book.entries("p1").value.last().fraction, 0.001f)
    }

    @Test
    fun `leaving it again moves it to the front, once`() {
        val book = ResumeBook(store)
        book.left("p1", film("a"), 60_000, hour)
        book.left("p1", film("b"), 60_000, hour)
        book.left("p1", film("a"), 120_000, hour)
        assertEquals(listOf("a", "b"), book.entries("p1").value.map { it.item.id })
        assertEquals(120_000L, book.position("p1", "a"))
    }

    @Test
    fun `the first seconds change nothing`() {
        val book = ResumeBook(store)
        assertNull(book.left("p1", film("a"), 9_000, hour))
        assertTrue(book.entries("p1").value.isEmpty())
        book.left("p1", film("a"), 30 * 60_000L, hour)
        // Opened again and closed at once: where it was left before stands.
        assertEquals(30 * 60_000L, book.left("p1", film("a"), 2_000, hour)?.positionMs)
    }

    @Test
    fun `leaving it at the end takes it out`() {
        val book = ResumeBook(store)
        book.left("p1", film("a"), 30 * 60_000L, hour)
        assertNull(book.left("p1", film("a"), hour - 30_000, hour))
        assertTrue(book.entries("p1").value.isEmpty())
        assertNull(book.position("p1", "a"))
        assertNull(store.get("resume/p1"))
    }

    @Test
    fun `the credits of a long film count as its end, a minute of a short one`() {
        // Two hours: the last four minutes.
        assertEquals(Left.PART_WAY, Left.of(2 * hour - 5 * 60_000L, 2 * hour))
        assertEquals(Left.FINISHED, Left.of(2 * hour - 3 * 60_000L, 2 * hour))
        // Twenty minutes: the last one.
        assertEquals(Left.PART_WAY, Left.of(18 * 60_000L, 20 * 60_000L))
        assertEquals(Left.FINISHED, Left.of(19 * 60_000L + 1_000, 20 * 60_000L))
        assertEquals(Left.BARELY_STARTED, Left.of(10_000, hour))
        // A length the player does not know never finishes.
        assertEquals(Left.PART_WAY, Left.of(50 * 60_000L, 0))
    }

    @Test
    fun `what it was opened from is kept, and stands when not said again`() {
        val book = ResumeBook(store)
        book.left("p1", episode(3), 60_000, hour, under = "Harbour Lights · Season 1")
        assertEquals("Harbour Lights · Season 1", book.entries("p1").value.single().under)
        book.left("p1", episode(3), 120_000, hour)
        assertEquals("Harbour Lights · Season 1", book.entries("p1").value.single().under)
        assertEquals("", Resume(film("a"), 1, 2).under)
    }

    @Test
    fun `only so many are kept, the oldest falling off`() {
        val book = ResumeBook(store, max = 3)
        (1..5).forEach { book.left("p1", film("$it"), 60_000, hour) }
        assertEquals(listOf("5", "4", "3"), book.entries("p1").value.map { it.item.id })
    }

    @Test
    fun `a new process reads back the same titles, whole`() {
        ResumeBook(store).apply {
            left("p1", film("a"), 20 * 60_000L, 2 * hour, now = 7)
            left("p1", episode(3), 60_000, hour, under = "Harbour Lights · Season 1", now = 8)
        }
        val again = ResumeBook(store).entries("p1").value
        assertEquals(listOf(episode(3), film("a")), again.map { it.item })
        assertEquals(Resume(film("a"), 20 * 60_000L, 2 * hour, "", 7), again.last())
        assertEquals("Harbour Lights · Season 1", again.first().under)
    }

    @Test
    fun `each portal has its own, and forgetting one leaves the other`() {
        val book = ResumeBook(store)
        book.left("p1", film("a"), 60_000, hour)
        book.left("p2", film("b"), 60_000, hour)
        book.forget("p1")
        assertTrue(book.entries("p1").value.isEmpty())
        assertEquals(listOf("b"), book.entries("p2").value.map { it.item.id })
        assertTrue(ResumeBook(store).entries("p1").value.isEmpty())
    }

    @Test
    fun `one title can be taken out`() {
        val book = ResumeBook(store)
        book.left("p1", film("a"), 60_000, hour)
        book.left("p1", film("b"), 60_000, hour)
        book.drop("p1", "a")
        book.drop("p1", "nothing")
        assertEquals(listOf("b"), ResumeBook(store).entries("p1").value.map { it.item.id })
    }

    @Test
    fun `what cannot be read back counts as nothing kept`() {
        store.put("resume/p1", "not json")
        assertTrue(ResumeBook(store).entries("p1").value.isEmpty())
        // A section or kind this version does not know: that entry is skipped, the rest kept.
        val good = ResumeBook.encode(listOf(Resume(film("a"), 1, 2)))
        store.put("resume/p2", good.replace("\"VOD\"", "\"HOLOGRAMS\""))
        assertTrue(ResumeBook(store).entries("p2").value.isEmpty())
        assertEquals(listOf(Resume(film("a"), 1, 2)), ResumeBook.decode(good))
    }
}
