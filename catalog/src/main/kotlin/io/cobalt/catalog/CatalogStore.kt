package io.cobalt.catalog

import io.cobalt.stalker.Channel
import io.cobalt.stalker.Genre
import kotlinx.coroutines.flow.Flow

/**
 * Where the channel list is kept between launches. Everything is keyed by
 * profile, and nothing one profile writes is visible to another.
 */
public interface CatalogStore {
    /** In the portal's order. */
    public fun genres(profileId: String): Flow<List<Genre>>

    /** By number. A null [genreId] means every channel. */
    public fun channels(profileId: String, genreId: String?): Flow<List<Channel>>

    /** When [replace] last ran for this profile, or null if never. */
    public suspend fun lastSync(profileId: String): Long?

    /** Swaps the profile's whole catalog for this one, in one transaction. */
    public suspend fun replace(profileId: String, genres: List<Genre>, channels: List<Channel>, at: Long)

    /** Forgets the profile's catalog. */
    public suspend fun clear(profileId: String)
}
