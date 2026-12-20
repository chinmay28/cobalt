package io.cobalt.tv

import io.cobalt.stalker.Guide
import io.cobalt.stalker.PortalError
import io.cobalt.stalker.PortalException
import io.cobalt.stalker.Programme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

@OptIn(ExperimentalCoroutinesApi::class)
class GuideGridTest {

    private val minute = 60_000L
    private val half = 30 * minute

    // 21:00 on some day, as half hours since the epoch.
    private val nine = 900_000 * half
    private val window = GridWindow(nine, nine + 6 * half)

    private fun show(title: String, fromMin: Long, toMin: Long) = Programme(title, nine + fromMin * minute, nine + toMin * minute)

    @Test
    fun `the window starts at the half hour now is in`() {
        assertEquals(window, GridWindow.at(nine + 17 * minute))
        assertEquals(window, GridWindow.at(nine))
        assertEquals(GridWindow(nine + half, nine + 5 * half), GridWindow.at(nine + 59 * minute, hours = 2))
        assertEquals(listOf(0L, 30, 60, 90, 120, 150), window.ticks().map { (it - nine) / minute })
    }

    @Test
    fun `a moment is a fraction across the window, held within it`() {
        assertEquals(0f, window.fraction(nine), 0f)
        assertEquals(0.5f, window.fraction(nine + 90 * minute), 0.0001f)
        assertEquals(0f, window.fraction(nine - half), 0f)
        assertEquals(1f, window.fraction(nine + 10 * half), 0f)
    }

    @Test
    fun `programmes fill the window, cut to it`() {
        val cells = window.cells(listOf(show("A", -20, 40), show("B", 40, 100), show("C", 100, 240)))
        assertEquals(listOf("A", "B", "C"), cells.map { it.programme?.title })
        assertEquals(listOf(0L to 40L, 40L to 100L, 100L to 180L), cells.map { (it.startMillis - nine) / minute to (it.endMillis - nine) / minute })
    }

    @Test
    fun `time nothing is listed for is a cell of its own`() {
        val cells = window.cells(listOf(show("A", 30, 60), show("B", 90, 120)))
        assertEquals(listOf(null, "A", null, "B", null), cells.map { it.programme?.title })
        assertEquals(nine, cells.first().startMillis)
        assertEquals(window.endMillis, cells.last().endMillis)
        // End to end, nothing overlapping.
        cells.zipWithNext().forEach { (a, b) -> assertEquals(a.endMillis, b.startMillis) }
    }

    @Test
    fun `a gap of a minute goes to the programme after it, a sliver at the end to the last`() {
        val cells = window.cells(listOf(show("A", 0, 59), show("B", 60, 179)))
        assertEquals(listOf("A", "B"), cells.map { it.programme?.title })
        assertEquals(nine + 59 * minute, cells[1].startMillis)
        assertEquals(window.endMillis, cells[1].endMillis)
    }

    @Test
    fun `programmes that overlap or are out of order are set straight`() {
        val cells = window.cells(listOf(show("B", 50, 120), show("A", 0, 60), show("Inside A", 10, 20), show("Gone", -90, -30)))
        assertEquals(listOf("A", "B", null), cells.map { it.programme?.title })
        assertEquals(nine + 60 * minute, cells[1].startMillis)
    }

    @Test
    fun `nothing to show is one empty cell`() {
        assertEquals(listOf(GridCell(null, window.startMillis, window.endMillis)), window.cells(emptyList()))
    }

    private class FakeGuide : Guide {
        val asked = mutableListOf<Int>()
        var gate: CompletableDeferred<Unit>? = null
        var fail = false
        var answer = mapOf("1" to listOf(Programme("News", 1, 2)))

        override suspend fun guide(hours: Int): Result<Map<String, List<Programme>>> {
            asked += hours
            gate?.await()
            if (fail) return Result.failure(PortalException(PortalError.Http(500)))
            return Result.success(answer)
        }

        override suspend fun day(channelId: String, date: LocalDate) = Result.success(emptyList<Programme>())
    }

    @Test
    fun `the portal is asked once, for an hour more than is shown`() = runTest {
        val guide = FakeGuide()
        var now = nine + 5 * minute
        val grid = GridGuide(guide, this, { now })
        assertNull(grid.ui.value.programmes)
        grid.refresh(10)
        assertTrue(grid.ui.value.loading)
        runCurrent()
        assertEquals(guide.answer, grid.ui.value.programmes)
        assertFalse(grid.ui.value.loading)
        now += 10 * minute
        grid.refresh(10)
        runCurrent()
        assertEquals(listOf(4), guide.asked)
    }

    @Test
    fun `it is asked again when the answer is old, and the window moves with the clock`() = runTest {
        val guide = FakeGuide()
        var now = nine + 5 * minute
        val grid = GridGuide(guide, this, { now })
        grid.refresh(10)
        runCurrent()
        now += 31 * minute
        grid.refresh(10)
        runCurrent()
        assertEquals(GridWindow.at(now), grid.ui.value.window)
        assertEquals(2, guide.asked.size)
    }

    @Test
    fun `a failure keeps what was held and is asked about again`() = runTest {
        val guide = FakeGuide()
        var now = nine
        val grid = GridGuide(guide, this, { now })
        grid.refresh(10)
        runCurrent()
        now += 20 * minute
        guide.fail = true
        grid.refresh(10)
        runCurrent()
        assertEquals(PortalError.Http(500), grid.ui.value.error)
        assertEquals(guide.answer, grid.ui.value.programmes)
        guide.fail = false
        now += 20 * minute
        grid.refresh(10)
        runCurrent()
        assertNull(grid.ui.value.error)
        assertEquals(3, guide.asked.size)
    }

    @Test
    fun `one question at a time, and none for a portal with too many channels`() = runTest {
        val guide = FakeGuide().apply { gate = CompletableDeferred() }
        val grid = GridGuide(guide, this, { nine }, maxChannels = 100)
        grid.refresh(10)
        runCurrent()
        grid.refresh(10)
        runCurrent()
        assertEquals(1, guide.asked.size)
        guide.gate!!.complete(Unit)
        runCurrent()

        val big = FakeGuide()
        val other = GridGuide(big, this, { nine }, maxChannels = 100)
        other.refresh(101)
        runCurrent()
        assertTrue(big.asked.isEmpty())
        assertFalse(other.ui.value.loading)
    }
}
