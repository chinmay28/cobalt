package io.cobalt.tv.save

import io.cobalt.profiles.Profile
import io.cobalt.stalker.PortalError
import io.cobalt.stalker.PortalException
import io.cobalt.stalker.StalkerPortal
import io.cobalt.stalker.Stream
import io.cobalt.stalker.portalError
import io.cobalt.transfers.LinkSource
import io.cobalt.transfers.Origin
import io.cobalt.transfers.TransferJob
import io.cobalt.transfers.Unobtainable
import io.cobalt.tv.Messages
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException

/**
 * The portal sessions that saving uses. A portal gives a MAC one token, so
 * two logins as the same box throw each other out: while the app has a portal
 * open on screen it lends that session here, and a transfer for that portal
 * uses it. With none lent (the app closed, or on another portal) the hub logs
 * in for itself, and lets its own session go the moment one is lent.
 */
class PortalHub(
    private val profile: suspend (id: String) -> Profile?,
    private val open: (Profile) -> StalkerPortal,
    private val log: (String) -> Unit = {},
) {
    private class Held(val profileId: String, val portal: StalkerPortal)

    private val lock = Mutex()
    private val lent = MutableStateFlow<Held?>(null)
    private val own = MutableStateFlow<Map<String, StalkerPortal>>(emptyMap())

    /** The app has [portal] open for [profileId]: transfers for it go through this one. */
    fun lend(profileId: String, portal: StalkerPortal) {
        lent.value = Held(profileId, portal)
        own.update { it - profileId }
    }

    /** The app closed [portal]. */
    fun takeBack(portal: StalkerPortal) {
        lent.update { if (it?.portal === portal) null else it }
    }

    /**
     * An open session for [profileId]: the one lent, else the hub's own,
     * logged in now if need be. Throws [PortalException] if the portal turns
     * the box away, [PortalGone] if the profile has been removed.
     */
    suspend fun portal(profileId: String): StalkerPortal {
        lent.value?.takeIf { it.profileId == profileId }?.let { return it.portal }
        return lock.withLock {
            lent.value?.takeIf { it.profileId == profileId }?.let { return it.portal }
            own.value[profileId]?.let { return it }
            val p = profile(profileId) ?: throw PortalGone()
            val portal = open(p)
            val opened = portal.open()
            opened.portalError()?.let { throw PortalException(it) }
            log("Saving: logged in to ${p.name} for a transfer")
            // Lent while logging in: the app's session has the token now.
            lent.value?.takeIf { it.profileId == profileId }?.let { return it.portal }
            own.update { it + (profileId to portal) }
            portal
        }
    }

    /** Forgets [portal] if it is the hub's own, so the next ask logs in afresh. */
    fun forget(portal: StalkerPortal) {
        own.update { held -> held.filterValues { it !== portal } }
    }

    /** Lets go of the hub's own sessions: nothing is being saved. */
    suspend fun release() {
        val held = own.value.values
        own.value = emptyMap()
        held.forEach { it.close() }
    }

    /**
     * The portals' keepalive for the hub's own sessions, for as long as the
     * caller runs it. A lent session is kept alive by the app while it is on
     * screen, and by this once it is not: [alsoLent] says when.
     */
    suspend fun keepAlive(alsoLent: Boolean = true) {
        own.collectLatest { held ->
            coroutineScope {
                held.values.forEach { portal -> launch { beat(portal) } }
                if (alsoLent) launch { lent.collectLatest { now -> now?.let { beat(it.portal) } } }
            }
        }
    }

    private suspend fun beat(portal: StalkerPortal) {
        // A session closed under the keepalive ends it; the next link opens another.
        try {
            portal.keepAlive()
        } catch (e: IllegalStateException) {
            forget(portal)
        }
    }
}

/** The portal a transfer was started from is no longer set up in the app. */
class PortalGone : IOException("The portal this was saved from is no longer set up")

/**
 * Fresh links for transfers, from whichever session the [hub] has for the
 * job's portal. A job that names nothing the portal can be asked for (one
 * queued from a title with no cmd) is [Unobtainable], and the portal is not
 * troubled with it.
 */
class PortalLinks(private val hub: PortalHub) : LinkSource {
    override suspend fun link(job: TransferJob): Stream {
        val media = (job.origin as? Origin.Media)?.toItem()
        if (media != null && !media.playable) throw Unobtainable(NOT_ASKABLE)
        var last: Exception? = null
        repeat(2) {
            val portal = try {
                hub.portal(job.profileId)
            } catch (e: PortalException) {
                throw IOException(Messages.portal(e.error).title, e)
            }
            try {
                val result = when (val origin = job.origin) {
                    is Origin.Media -> portal.mediaStream(media ?: origin.toItem())
                    is Origin.Live -> portal.streamUrl(origin.toChannel())
                }
                result.getOrNull()?.let { return it }
                throw IOException(Messages.portal(result.portalError() ?: PortalError.Malformed("link")).title)
            } catch (e: IllegalStateException) {
                // The session was closed between being handed out and being asked.
                hub.forget(portal)
                last = e
            }
        }
        throw IOException("The portal session closed", last)
    }

    companion object {
        /** What a job says that was queued with nothing to ask the portal for. */
        const val NOT_ASKABLE = "This was queued in a way the portal cannot be asked for. Remove it, and download it again."
    }
}
