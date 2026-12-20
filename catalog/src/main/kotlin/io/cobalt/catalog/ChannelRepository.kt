package io.cobalt.catalog

import io.cobalt.stalker.Channel
import io.cobalt.stalker.Genre
import io.cobalt.stalker.LiveTv
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * One profile's channels: read from the cache, so the list is there the
 * moment the app opens, and fetched again when the profile opens and the
 * cache is older than [SyncPolicy.maxAgeMillis].
 */
public class ChannelRepository(
    private val profileId: String,
    private val store: CatalogStore,
    private val liveTv: LiveTv,
    private val clock: Clock = Clock.System,
    private val policy: SyncPolicy = SyncPolicy(),
) {
    private val refreshing = Mutex()

    /** The portal's genres, with "All" first. One is made up if the portal has none. */
    public val genres: Flow<List<Genre>> = store.genres(profileId).map { list ->
        val all = list.firstOrNull { it.id == Genre.ALL } ?: Genre(Genre.ALL, "All")
        listOf(all) + list.filter { it.id != Genre.ALL }
    }

    /** Channels in [genreId] by number; every channel for [Genre.ALL] or null. */
    public fun channels(genreId: String? = null): Flow<List<Channel>> =
        store.channels(profileId, genreId?.takeIf { it != Genre.ALL })

    /**
     * Fetches the catalog if it is stale, or always when [force] is set.
     * Concurrent calls wait for the one under way rather than fetch twice.
     * A portal without genres still gets its channels stored; a failure to
     * fetch channels leaves the cache as it was.
     *
     * @return whether anything was fetched, or the portal's error.
     */
    public suspend fun refresh(force: Boolean = false): Result<Boolean> = refreshing.withLock {
        if (!force && !policy.isStale(store.lastSync(profileId), clock.now())) return@withLock Result.success(false)
        val channels = liveTv.channels().getOrElse { return@withLock Result.failure(it) }
        val genres = liveTv.genres().getOrDefault(emptyList())
        store.replace(profileId, genres, channels, clock.now())
        Result.success(true)
    }
}
