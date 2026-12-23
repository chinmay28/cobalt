package io.cobalt.tv.cast

import android.content.Context
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.CastStateListener
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import io.cobalt.player.PlayerController
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executor

/** A cast device found on the network, to choose from. */
data class CastDevice(val id: String, val name: String, val description: String?)

/**
 * Google Cast for a phone: finds devices, connects to one, and while a
 * session is up has the player [follow]ed play there instead (a
 * [ChromecastSink]). A session that ends brings playback back to the phone.
 *
 * Only made on a touch device with Google Play services ([start]); a TV never
 * has one, so Cast never starts there.
 */
class CastManager private constructor(context: Context, private val cast: CastContext) {

    private val router = MediaRouter.getInstance(context)
    private val selector: MediaRouteSelector = cast.mergedSelector ?: MediaRouteSelector.EMPTY

    private val _ui = MutableStateFlow(CastUi.of(cast.castState, null))
    val ui: StateFlow<CastUi> = _ui.asStateFlow()

    private val _devices = MutableStateFlow<List<CastDevice>>(emptyList())

    /** Devices seen while [scanning]; the list a picker shows. */
    val devices: StateFlow<List<CastDevice>> = _devices.asStateFlow()

    private var player: PlayerController? = null
    private var sink: ChromecastSink? = null

    private val stateListener = CastStateListener { state -> _ui.value = CastUi.of(state, sink?.name ?: deviceName()) }

    private val sessions = object : SessionManagerListener<CastSession> {
        override fun onSessionStarted(session: CastSession, sessionId: String) = attach(session)
        override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) = attach(session)
        override fun onSessionEnded(session: CastSession, error: Int) = detach()
        override fun onSessionStarting(session: CastSession) = Unit
        override fun onSessionStartFailed(session: CastSession, error: Int) = Unit
        override fun onSessionEnding(session: CastSession) = Unit
        override fun onSessionResuming(session: CastSession, sessionId: String) = Unit
        override fun onSessionResumeFailed(session: CastSession, error: Int) = Unit
        override fun onSessionSuspended(session: CastSession, reason: Int) = Unit
    }

    private val routes = object : MediaRouter.Callback() {
        override fun onRouteAdded(router: MediaRouter, route: MediaRouter.RouteInfo) = refresh()
        override fun onRouteRemoved(router: MediaRouter, route: MediaRouter.RouteInfo) = refresh()
        override fun onRouteChanged(router: MediaRouter, route: MediaRouter.RouteInfo) = refresh()
    }

    private val _allowed = MutableStateFlow(true)

    /** Whether casting is allowed: see [allow]. */
    val allowed: StateFlow<Boolean> = _allowed.asStateFlow()

    init {
        cast.addCastStateListener(stateListener)
        cast.sessionManager.addSessionManagerListener(sessions, CastSession::class.java)
        cast.sessionManager.currentCastSession?.takeIf { it.isConnected }?.let(::attach)
    }

    /**
     * Plays through [player] from now on: the app's one player, again when
     * it is replaced. If a session is up, what it plays moves to the device.
     */
    fun follow(player: PlayerController) {
        if (this.player === player) return
        this.player = player
        sink?.let(player::castTo)
    }

    /**
     * Allows casting, or, with [yes] false, ends it and lets no session play
     * anything. A cast device fetches the stream itself, straight from the
     * portal's server: while everything is to go by the VPS it must not.
     */
    fun allow(yes: Boolean) {
        _allowed.value = yes
        if (!yes && cast.sessionManager.currentCastSession != null) {
            detach()
            disconnect()
        }
    }

    /** Looks for devices actively, for as long as a picker is open. */
    fun scanning(on: Boolean) {
        if (on) {
            router.addCallback(selector, routes, MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN)
            refresh()
        } else {
            router.removeCallback(routes)
        }
    }

    fun connect(device: CastDevice) {
        if (!_allowed.value) return
        router.routes.firstOrNull { it.id == device.id }?.select()
    }

    /** Ends the session and stops the receiver; playback comes back here. */
    fun disconnect() {
        cast.sessionManager.endCurrentSession(true)
    }

    private fun refresh() {
        _devices.value = router.routes
            .filter { !it.isDefault && it.isEnabled && it.matchesSelector(selector) }
            .map { CastDevice(it.id, it.name, it.description) }
    }

    private fun attach(session: CastSession) {
        // Started from outside the app, or resumed by the framework.
        if (!_allowed.value) return disconnect()
        if (sink != null) return
        val device = ChromecastSink(session)
        sink = device
        _ui.value = CastUi.Connected(device.name)
        player?.castTo(device)
    }

    private fun detach() {
        val device = sink ?: return
        sink = null
        device.release()
        player?.stopCasting()
        _ui.value = CastUi.of(cast.castState, null)
    }

    private fun deviceName(): String? = cast.sessionManager.currentCastSession?.castDevice?.friendlyName

    companion object {
        /**
         * Starts Cast, handing [ready] a manager once the framework is up;
         * nothing without Google Play services, or if Cast will not start.
         */
        fun start(context: Context, main: Executor, ready: (CastManager) -> Unit) {
            val app = context.applicationContext
            val services = runCatching { GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(app) }
                .getOrDefault(ConnectionResult.SERVICE_MISSING)
            if (services != ConnectionResult.SUCCESS) return
            runCatching {
                CastContext.getSharedInstance(app, main).addOnSuccessListener(main) { cast -> ready(CastManager(app, cast)) }
            }
        }
    }
}
