package io.cobalt.stalker

import kotlinx.coroutines.flow.StateFlow

/*
 * The contract the rest of the app builds on.
 *
 * - No method throws for portal or network failures: they return a Result
 *   whose failure is a PortalException (read it with Result.portalError()).
 *   Only programmer errors throw — calling LiveTv before open(), say.
 * - Every method is main-safe and cancellable.
 * - streamUrl never returns a cached value.
 * - The session owns the token, its refresh and the keepalive. Callers never
 *   see a token.
 */

public fun interface PortalResolver {
    /** Normalizes the user's URL and finds the API endpoint. */
    public suspend fun resolve(config: PortalConfig): Result<ResolvedPortal>
}

public interface StalkerSession {
    public val state: StateFlow<SessionState>

    /** Logs in: discovery if needed, handshake, then the box's profile. */
    public suspend fun open(): Result<AccountInfo>

    /**
     * Tells the portal the box is still on, every `watchdog_timeout` seconds,
     * until cancelled. Run it while the app is in the foreground. Failures
     * are logged and do not end it.
     *
     * @throws IllegalStateException if the session is not open.
     */
    public suspend fun keepAlive(): Nothing

    /** Forgets the session. It can be opened again. */
    public suspend fun close()
}

public interface LiveTv {
    public suspend fun genres(): Result<List<Genre>>

    /** Every channel, ordered by number. */
    public suspend fun channels(): Result<List<Channel>>

    /** A fresh link for [channel]: always asks the portal. */
    public suspend fun streamUrl(channel: Channel): Result<Stream>

    /** Now and next, for one channel. Empty when the portal has no guide. */
    public suspend fun shortEpg(channelId: String): Result<List<Programme>>
}
