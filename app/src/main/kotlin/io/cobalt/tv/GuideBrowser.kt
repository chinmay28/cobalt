package io.cobalt.tv

import io.cobalt.stalker.Channel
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
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * The full guide for one channel at a time: a day of its programmes, and the
 * days that can be chosen — back as far as the channel is kept for catch-up,
 * and [DAYS_AHEAD] ahead.
 *
 * Each channel's day is fetched once and kept for [ttlMillis]; a failure is
 * not kept, so choosing the day again asks again. A load for a channel or day
 * that is no longer on show is cancelled.
 */
class GuideBrowser(
    private val guide: Guide,
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val ttlMillis: Long = 30 * 60 * 1000L,
) {
    private val _ui = MutableStateFlow<GuideUi?>(null)

    /** Null until a channel is shown. */
    val ui: StateFlow<GuideUi?> = _ui.asStateFlow()

    private class Kept(val programmes: List<Programme>, val at: Long)

    private val cache = HashMap<Pair<String, LocalDate>, Kept>()
    private var job: Job? = null

    /** Shows [channel] on [day], today if not given or not one of its days. */
    fun show(channel: Channel, day: LocalDate? = null) {
        val days = days(channel)
        val today = today()
        val chosen = day?.takeIf { it in days } ?: today
        val current = _ui.value
        if (current != null && current.channel == channel && current.day == chosen && current.error == null) return
        load(GuideUi(channel, days, chosen, today))
    }

    fun selectDay(day: LocalDate) {
        val ui = _ui.value ?: return
        if (day !in ui.days || (day == ui.day && ui.error == null)) return
        load(ui.copy(day = day))
    }

    fun retry() {
        val ui = _ui.value ?: return
        load(ui)
    }

    /** The days [channel] can be shown for, oldest first. */
    fun days(channel: Channel): List<LocalDate> {
        val today = today()
        val back = channel.catchupDays.coerceIn(0, MAX_DAYS_BACK).toLong()
        return (-back..DAYS_AHEAD.toLong()).map { today.plusDays(it) }
    }

    private fun today(): LocalDate = Instant.ofEpochMilli(now()).atZone(zone).toLocalDate()

    private fun load(target: GuideUi) {
        job?.cancel()
        val key = target.channel.id to target.day
        cache[key]?.takeIf { now() - it.at < ttlMillis }?.let {
            _ui.value = target.copy(programmes = it.programmes, loading = false, error = null)
            return
        }
        _ui.value = target.copy(programmes = null, loading = true, error = null)
        job = scope.launch {
            val result = guide.day(target.channel.id, target.day)
            val programmes = result.getOrNull()
            if (programmes != null) cache[key] = Kept(programmes, now())
            val shown = _ui.value
            if (shown?.channel != target.channel || shown.day != target.day) return@launch
            _ui.value = shown.copy(programmes = programmes, loading = false, error = result.portalError())
        }
    }

    companion object {
        const val DAYS_AHEAD = 1
        const val MAX_DAYS_BACK = 14
    }
}

data class GuideUi(
    val channel: Channel,
    /** Oldest first. */
    val days: List<LocalDate>,
    val day: LocalDate,
    val today: LocalDate,
    /** Null while loading or after a failure. */
    val programmes: List<Programme>? = null,
    val loading: Boolean = false,
    val error: PortalError? = null,
) {
    /** The programme on at [nowMillis], if the day on show has it. */
    fun onNow(nowMillis: Long): Programme? = programmes?.firstOrNull { it.startMillis <= nowMillis && nowMillis < it.endMillis }
}

/** What OK on a programme in the guide does. */
sealed interface GuideAction {
    /** It is on now: watch the channel live. */
    data object WatchLive : GuideAction

    /** It is over (or under way) and kept: play it back from the start. */
    data object PlayBack : GuideAction

    /** It has not started: nothing to play yet. */
    data class NotYet(val startsAt: Long) : GuideAction

    /** It is over and the portal kept no recording. */
    data object Gone : GuideAction

    companion object {
        /**
         * What [programme] offers at [nowMillis]. A programme under way and
         * also kept is played live: the channel is what the user is likelier
         * to want, and the guide offers its start separately.
         */
        fun of(programme: Programme, nowMillis: Long, catchup: Boolean): GuideAction = when {
            programme.startMillis > nowMillis -> NotYet(programme.startMillis)
            nowMillis < programme.endMillis -> WatchLive
            catchup && programme.replayable(nowMillis) -> PlayBack
            else -> Gone
        }
    }
}
