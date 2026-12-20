package io.cobalt.tv

import io.cobalt.stalker.Channel
import io.cobalt.stalker.MediaItem
import io.cobalt.stalker.MediaLibrary
import io.cobalt.stalker.MediaQuery
import io.cobalt.stalker.MediaSection
import io.cobalt.stalker.PortalError
import io.cobalt.stalker.portalError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Search across the portal: channels by name or number, from the list
 * already on the TV, at once; and the video club and series, asked of the
 * portal once typing pauses for [pauseMillis].
 *
 * Text shorter than [MIN_LENGTH] searches nothing. Each new text cancels
 * the portal search for the one before.
 */
class SearchModel(
    private val channels: () -> List<Channel>,
    private val library: MediaLibrary,
    private val scope: CoroutineScope,
    private val pauseMillis: Long = 500,
) {
    private val _ui = MutableStateFlow(SearchUi())
    val ui: StateFlow<SearchUi> = _ui.asStateFlow()

    private var job: Job? = null

    fun search(text: String) {
        val query = text.trim()
        if (query == _ui.value.query && text == _ui.value.text) return
        job?.cancel()
        if (query.length < MIN_LENGTH) {
            _ui.value = SearchUi(text = text, query = query)
            return
        }
        _ui.value = SearchUi(text = text, query = query, channels = matchChannels(query), loading = true)
        job = scope.launch {
            delay(pauseMillis)
            val films = async { library.items(MediaQuery(MediaSection.VOD, search = query), 1) }
            val series = async { library.items(MediaQuery(MediaSection.SERIES, search = query), 1) }
            val f = films.await()
            val s = series.await()
            _ui.update {
                if (it.query != query) return@update it
                it.copy(
                    films = f.getOrNull()?.items.orEmpty(),
                    series = s.getOrNull()?.items.orEmpty(),
                    loading = false,
                    // Only an error if both failed: a portal may have one module and not the other.
                    error = if (f.isFailure && s.isFailure) f.portalError() else null,
                )
            }
        }
    }

    fun clear() = search("")

    /** Channels whose name holds every word of [query], or whose number is it. */
    internal fun matchChannels(query: String): List<Channel> {
        val words = query.lowercase().split(' ').filter { it.isNotEmpty() }
        val number = query.toIntOrNull()
        return channels().filter { c ->
            c.number == number || words.all { it in c.name.lowercase() }
        }.sortedWith(compareBy({ it.number != number }, { !it.name.lowercase().startsWith(words.first()) }, { it.number }))
            .take(MAX_CHANNELS)
    }

    companion object {
        const val MIN_LENGTH = 2
        const val MAX_CHANNELS = 30
    }
}

data class SearchUi(
    /** As typed. */
    val text: String = "",
    /** Trimmed: what was searched for. */
    val query: String = "",
    val channels: List<Channel> = emptyList(),
    val films: List<MediaItem> = emptyList(),
    val series: List<MediaItem> = emptyList(),
    val loading: Boolean = false,
    val error: PortalError? = null,
) {
    val searched: Boolean get() = query.length >= SearchModel.MIN_LENGTH
    val empty: Boolean get() = searched && !loading && channels.isEmpty() && films.isEmpty() && series.isEmpty()
}
