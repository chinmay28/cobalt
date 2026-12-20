package io.cobalt.tv

import io.cobalt.stalker.Guide
import io.cobalt.stalker.PortalError
import io.cobalt.stalker.Programme
import io.cobalt.stalker.portalError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** A stretch of the clock that a grid of channels sets its programmes out against. */
data class GridWindow(val startMillis: Long, val endMillis: Long) {
    init {
        require(endMillis > startMillis) { "a window ends after it starts" }
    }

    val lengthMillis: Long get() = endMillis - startMillis

    /** Where [millis] falls across the window: 0 at its start, 1 at its end, and no further either way. */
    fun fraction(millis: Long): Float = ((millis - startMillis).toFloat() / lengthMillis).coerceIn(0f, 1f)

    /** The half hours in the window, from its start; its end is not one of them. */
    fun ticks(): List<Long> = (startMillis until endMillis step HALF_HOUR).toList()

    /**
     * [programmes] as cells that fill the window from end to end, in order.
     * A programme is cut to the part of it inside the window, and to what
     * the one before it left; one wholly outside is left out. Time nothing
     * is listed for is a cell without a programme, unless it is under
     * [MIN_GAP], which the programme after it takes up. With nothing to
     * show, one empty cell spans the window.
     */
    fun cells(programmes: List<Programme>): List<GridCell> {
        val out = ArrayList<GridCell>()
        var cursor = startMillis
        for (p in programmes.sortedBy { it.startMillis }) {
            if (cursor >= endMillis) break
            var from = maxOf(p.startMillis, cursor)
            val to = minOf(p.endMillis, endMillis)
            if (to <= from) continue
            if (from - cursor in 1 until MIN_GAP) from = cursor
            if (from > cursor) out += GridCell(null, cursor, from)
            out += GridCell(p, from, to)
            cursor = to
        }
        if (cursor < endMillis) {
            val last = out.lastOrNull()
            // A sliver at the end goes to the last programme rather than standing alone.
            if (last?.programme != null && endMillis - cursor < MIN_GAP) {
                out[out.lastIndex] = last.copy(endMillis = endMillis)
            } else {
                out += GridCell(null, cursor, endMillis)
            }
        }
        return out
    }

    companion object {
        const val HALF_HOUR = 30 * 60 * 1000L
        const val MIN_GAP = 2 * 60 * 1000L

        /** [hours] of the clock from the half hour [nowMillis] is in. */
        fun at(nowMillis: Long, hours: Int = 3): GridWindow {
            val start = nowMillis - Math.floorMod(nowMillis, HALF_HOUR)
            return GridWindow(start, start + hours * 2 * HALF_HOUR)
        }
    }
}

/** One box of the grid: a programme, or time nothing is listed for, between two moments of the window. */
data class GridCell(val programme: Programme?, val startMillis: Long, val endMillis: Long)

/**
 * The guide for every channel at once, for the next few hours: what a grid of
 * channels against the clock is drawn from.
 *
 * - The window starts at the half hour now is in and moves on with the clock,
 *   each time [refresh] is called.
 * - The portal is asked once for all channels, and again when the answer is
 *   [ttlMillis] old or the window has moved past what it covered. A failure is
 *   not kept: the next [refresh] asks again.
 * - A portal with more than [maxChannels] channels is not asked: the answer
 *   would be every one's programmes in one piece. Its rows have only what
 *   each channel's own now-and-next gives.
 */
class GridGuide(
    private val guide: Guide,
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
    private val hours: Int = 3,
    private val ttlMillis: Long = 15 * 60 * 1000L,
    private val maxChannels: Int = 1500,
) {
    private val _ui = MutableStateFlow(GridUi(GridWindow.at(now(), hours)))
    val ui: StateFlow<GridUi> = _ui.asStateFlow()

    private var job: Job? = null
    private var fetchedAt: Long? = null
    private var coversUntil = 0L

    /** Brings the window up to the clock, and asks the portal if what is held will no longer do. */
    fun refresh(channelCount: Int) {
        val at = now()
        val window = GridWindow.at(at, hours)
        if (window != _ui.value.window) _ui.value = _ui.value.copy(window = window)
        if (channelCount > maxChannels || job?.isActive == true) return
        val fresh = fetchedAt?.let { at - it < ttlMillis && coversUntil >= window.endMillis } ?: false
        if (fresh) return
        _ui.value = _ui.value.copy(loading = true, error = null)
        // An hour over, so the window can move on a while before the answer runs out.
        val asked = (hours + 1).coerceIn(1, 24)
        job = scope.launch {
            val result = guide.guide(asked)
            val programmes = result.getOrNull()
            if (programmes != null) {
                fetchedAt = at
                coversUntil = at + asked * 60 * 60 * 1000L
            }
            _ui.value = _ui.value.copy(
                programmes = programmes ?: _ui.value.programmes,
                loading = false,
                error = result.portalError(),
            )
        }
    }
}

data class GridUi(
    val window: GridWindow,
    /** Every channel's programmes by channel id; null until the portal has answered. */
    val programmes: Map<String, List<Programme>>? = null,
    val loading: Boolean = false,
    val error: PortalError? = null,
)
