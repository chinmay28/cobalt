package io.cobalt.tv

import io.cobalt.stalker.Favourites
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The favourite channels, as the portal keeps them, so every box on the
 * account sees the same ones.
 *
 * - [ids] changes the moment the user toggles, and is put back if the
 *   portal refuses; the portal is always sent the whole set.
 * - Toggles are sent one at a time, in order, so quick presses cannot leave
 *   the portal with an older set than the screen shows.
 * - Until [load] answers, [ids] is empty and toggling still works: a portal
 *   without favourites refuses, and the toggle is put back.
 */
class FavouritesBook(private val portal: Favourites) {
    private val _ids = MutableStateFlow<List<String>>(emptyList())

    /** Favourite channel ids, newest last. */
    val ids: StateFlow<List<String>> = _ids.asStateFlow()

    private val sending = Mutex()

    /** Fetches the set from the portal; on failure keeps what is shown. */
    suspend fun load(): Result<List<String>> = sending.withLock {
        portal.favouriteIds().onSuccess { _ids.value = it }
    }

    fun contains(channelId: String): Boolean = channelId in _ids.value

    /**
     * Adds [channelId] if it is not a favourite, removes it if it is.
     *
     * @return whether it is now a favourite, or why the portal refused.
     */
    suspend fun toggle(channelId: String): Result<Boolean> = sending.withLock {
        val before = _ids.value
        val adding = channelId !in before
        val after = if (adding) before + channelId else before - channelId
        _ids.value = after
        portal.setFavourites(after).fold(
            onSuccess = { Result.success(adding) },
            onFailure = { e ->
                // Only undo this toggle: the list may have been reloaded since.
                _ids.value = if (adding) _ids.value - channelId else (_ids.value + channelId).distinct()
                Result.failure(e)
            },
        )
    }

    companion object {
        /** The made-up genre whose channels are the favourites. */
        const val GENRE_ID = "cobalt:favourites"
    }
}
