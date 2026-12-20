package io.cobalt.profiles

import kotlinx.coroutines.flow.Flow

/**
 * The user's portals. Every write is atomic: a crash mid-write leaves the
 * previous list intact.
 */
public interface ProfileRepository {
    /** All profiles, in the order they were added. */
    public val profiles: Flow<List<Profile>>

    /** The profile last opened, if it still exists. */
    public val lastOpenedId: Flow<String?>

    /** Adds [profile], or replaces the one with its id. */
    public suspend fun save(profile: Profile)

    public suspend fun delete(id: String)

    public suspend fun get(id: String): Profile?

    /** Remembers where the portal's API answered. No-op for an unknown id. */
    public suspend fun setResolvedEndpoint(id: String, endpoint: String)

    /** Remembers the channel to open with next time. No-op for an unknown id. */
    public suspend fun setLastChannel(id: String, channelId: String)

    public suspend fun setLastOpened(id: String)
}
