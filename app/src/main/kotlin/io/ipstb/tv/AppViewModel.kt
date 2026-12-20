package io.ipstb.tv

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.ipstb.catalog.ChannelRepository
import io.ipstb.catalog.EpgRepository
import io.ipstb.player.PlaybackState
import io.ipstb.player.PlayerController
import io.ipstb.player.StreamSource
import io.ipstb.profiles.Profile
import io.ipstb.profiles.ProfileDraft
import io.ipstb.stalker.Channel
import io.ipstb.stalker.DiagnosticsLog
import io.ipstb.stalker.Genre
import io.ipstb.stalker.PortalError
import io.ipstb.stalker.PortalException
import io.ipstb.stalker.PortalUrl
import io.ipstb.stalker.StalkerPortal
import io.ipstb.stalker.portalError
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.TimeZone
import java.util.UUID

/** A portal the app is logged in to, and what hangs off it. */
class ActiveSession(
    val profile: Profile,
    val portal: StalkerPortal,
    val channels: ChannelRepository,
    val epg: EpgRepository,
    val endpoint: String,
) {
    val host: String = PortalUrl.normalize(profile.portalUrl)?.substringAfter("://") ?: profile.portalUrl
    val cleartext: Boolean = endpoint.startsWith("http://")
}

/** Whether the channel list is being fetched, and how the last fetch went. */
sealed interface CatalogStatus {
    data object Idle : CatalogStatus
    data object Updating : CatalogStatus
    data class Failed(val error: PortalError) : CatalogStatus
}

@OptIn(ExperimentalCoroutinesApi::class)
class AppViewModel(app: Application) : AndroidViewModel(app) {

    private val graph = (app as IpstbApp).graph

    var screen: Screen by mutableStateOf(Screen.Profiles)
        private set

    val profiles: StateFlow<List<Profile>?> = graph.profiles.profiles
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    var session: ActiveSession? by mutableStateOf(null)
        private set

    var catalogStatus: CatalogStatus by mutableStateOf(CatalogStatus.Idle)
        private set

    var selectedGenreId: String by mutableStateOf(Genre.ALL)
        private set

    /** Digits typed on the remote, shown while a number is being entered. */
    var numberTyped: String by mutableStateOf("")
        private set

    var toast: String? by mutableStateOf(null)
        private set

    var forceSoftwareDecoder: Boolean by mutableStateOf(graph.settings.forceSoftwareDecoder)
        private set

    /** The one player. Replaced only when the decoder setting changes. */
    var player: PlayerController by mutableStateOf(newPlayer())
        private set

    /** The channels of the genre on show: what Up and Down step through. */
    val channelsInGenre: StateFlow<List<Channel>> =
        snapshotFlow { session to selectedGenreId }
            .flatMapLatest { (s, genre) -> s?.channels?.channels(genre) ?: flowOf(emptyList()) }
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Every channel: what the number keys look up. */
    private val allChannels: StateFlow<List<Channel>> =
        snapshotFlow { session }
            .flatMapLatest { s -> s?.channels?.channels() ?: flowOf(emptyList()) }
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private var connectJob: Job? = null
    /** The catalog fetches of the open session, cancelled with it. */
    private val sessionJobs = mutableListOf<Job>()
    private var numberJob: Job? = null
    private var toastJob: Job? = null
    private val numberEntry = ChannelNumberEntry()
    private var previousChannel: Channel? = null
    private var resumeOnForeground: Channel? = null

    init {
        // Open where the user left off, as a set-top box does.
        viewModelScope.launch {
            val last = graph.profiles.lastOpenedId.first() ?: return@launch
            graph.profiles.get(last)?.let { if (screen == Screen.Profiles) connect(it) }
        }
    }

    // --- Profiles -------------------------------------------------------

    fun addProfile() {
        screen = Screen.Editor(null)
    }

    fun editProfile(profile: Profile) {
        screen = Screen.Editor(profile.id)
    }

    suspend fun profile(id: String): Profile? = graph.profiles.get(id)

    /** Saves a valid draft. A new portal is opened straight away. */
    fun saveProfile(id: String?, draft: ProfileDraft) {
        viewModelScope.launch {
            val previous = id?.let { graph.profiles.get(it) }
            val profile = draft.toProfile(id ?: UUID.randomUUID().toString(), previous)
            graph.profiles.save(profile)
            if (previous == null || previous != profile) graph.catalog.clear(profile.id)
            if (previous == null) connect(profile) else screen = Screen.Profiles
        }
    }

    fun deleteProfile(profile: Profile) {
        viewModelScope.launch {
            if (session?.profile?.id == profile.id) closeSession()
            graph.profiles.delete(profile.id)
            graph.catalog.clear(profile.id)
            showToast("Removed ${profile.name}")
        }
    }

    fun showProfiles() {
        connectJob?.cancel()
        closeSession()
        screen = Screen.Profiles
    }

    // --- Login ------------------------------------------------------------

    fun connect(profile: Profile) {
        connectJob?.cancel()
        closeSession()
        screen = Screen.Connecting(profile)
        connectJob = viewModelScope.launch {
            val portal = StalkerPortal(profile.portalConfig(TimeZone.getDefault().id), graph.http, log = ::note)
            note(
                "Logging in to ${profile.portalUrl} as ${profile.mac}, model ${profile.model}" +
                    (profile.resolvedEndpoint?.let { ", endpoint $it from the last login" } ?: ""),
            )
            val opened = portal.open()
            val account = opened.getOrElse {
                val error = opened.portalError() ?: PortalError.Malformed("login")
                note("Login failed: $error")
                screen = Screen.LoginFailed(profile, error)
                return@launch
            }
            note("Logged in at ${account.endpoint}")
            if (account.endpoint != profile.resolvedEndpoint) graph.profiles.setResolvedEndpoint(profile.id, account.endpoint)
            graph.profiles.setLastOpened(profile.id)
            val s = ActiveSession(
                profile = profile.copy(resolvedEndpoint = account.endpoint),
                portal = portal,
                channels = ChannelRepository(profile.id, graph.catalog, portal),
                epg = EpgRepository(portal),
                endpoint = account.endpoint,
            )
            session = s
            selectedGenreId = Genre.ALL
            screen = Screen.Browse
            val firstFetch = viewModelScope.launch { refreshCatalog(s, force = true) }
            sessionJobs += firstFetch
            sessionJobs += viewModelScope.launch {
                firstFetch.join()
                while (true) {
                    delay(60 * 60 * 1000L)
                    refreshCatalog(s, force = false)
                }
            }
            resumeLastChannel(s, firstFetch)
        }
    }

    private suspend fun refreshCatalog(s: ActiveSession, force: Boolean) {
        catalogStatus = CatalogStatus.Updating
        val result = s.channels.refresh(force)
        catalogStatus = result.portalError()?.let { CatalogStatus.Failed(it) } ?: CatalogStatus.Idle
        result.portalError()?.let { note("Fetching channels failed: $it") }
    }

    fun refreshChannels() {
        val s = session ?: return
        viewModelScope.launch { refreshCatalog(s, force = true) }
    }

    fun clearChannelCache() {
        val s = session ?: return
        viewModelScope.launch {
            graph.catalog.clear(s.profile.id)
            s.epg.clear()
            refreshCatalog(s, force = true)
        }
    }

    /**
     * Tunes the preview to the channel watched last: from the cache at once,
     * or once the first fetch is in.
     */
    private suspend fun resumeLastChannel(s: ActiveSession, firstFetch: Job) {
        val id = s.profile.lastChannelId ?: return
        val channel = s.channels.channels().first().firstOrNull { it.id == id }
            ?: run {
                firstFetch.join()
                s.channels.channels().first().firstOrNull { it.id == id }
            }
            ?: return
        if (session === s && player.channel == null) player.play(channel)
    }

    private fun closeSession() {
        sessionJobs.forEach { it.cancel() }
        sessionJobs.clear()
        player.stopPlayback()
        previousChannel = null
        numberEntry.clear()
        numberTyped = ""
        val s = session ?: return
        session = null
        catalogStatus = CatalogStatus.Idle
        viewModelScope.launch { s.portal.close() }
    }

    /**
     * The portal's keepalive, for as long as the caller runs it: the
     * activity, while it is in the foreground.
     */
    suspend fun keepAlive() {
        snapshotFlow { session }.collectLatest { it?.portal?.keepAlive() }
    }

    // --- Browsing and playing ---------------------------------------------

    fun selectGenre(id: String) {
        selectedGenreId = id
    }

    /** OK on a channel: watch it full screen, tuning to it first if it isn't on. */
    fun watch(channel: Channel) {
        if (player.channel?.id != channel.id || player.state.value is PlaybackState.Failed) tune(channel)
        screen = Screen.Player
    }

    fun tune(channel: Channel) {
        val current = player.channel
        if (current != null && current.id != channel.id) previousChannel = current
        player.play(channel)
        val s = session ?: return
        viewModelScope.launch { graph.profiles.setLastChannel(s.profile.id, channel.id) }
    }

    fun retry() {
        player.channel?.let { player.play(it) }
    }

    /** Up (+1) or Down (-1): the next channel in the list on show, wrapping round. */
    fun zap(step: Int) {
        val list = channelsInGenre.value.ifEmpty { allChannels.value }
        if (list.isEmpty()) return
        val at = list.indexOfFirst { it.id == player.channel?.id }
        val next = if (at < 0) list.first() else list[(at + step).mod(list.size)]
        tune(next)
    }

    /** Back to the channel before this one. */
    fun recall() {
        val previous = previousChannel ?: return showToast("No previous channel")
        tune(previous)
    }

    /** A number key: gathered, then tuned after a pause or at four digits. */
    fun digit(d: Int) {
        val complete = numberEntry.push(d)
        numberTyped = numberEntry.digits
        numberJob?.cancel()
        if (complete) {
            commitNumber()
        } else {
            numberJob = viewModelScope.launch {
                delay(1_500)
                commitNumber()
            }
        }
    }

    private fun commitNumber() {
        val number = numberEntry.take()
        numberTyped = ""
        if (number == null) return
        val channel = allChannels.value.firstOrNull { it.number == number } ?: return showToast("No channel $number")
        if (screen == Screen.Player) tune(channel) else watch(channel)
    }

    fun backToBrowse() {
        screen = Screen.Browse
    }

    // --- Settings ---------------------------------------------------------

    fun openSettings() {
        screen = Screen.Settings(returnTo = screen)
    }

    fun closeSettings(from: Screen.Settings) {
        screen = from.returnTo
    }

    fun useSoftwareDecoder(on: Boolean) {
        if (on == forceSoftwareDecoder) return
        graph.settings.forceSoftwareDecoder = on
        forceSoftwareDecoder = on
        val playing = player.channel
        player.release()
        player = newPlayer()
        playing?.let { player.play(it) }
    }

    // --- Diagnostics ------------------------------------------------------

    val diagnostics: DiagnosticsLog get() = graph.diagnostics

    fun openDiagnostics() {
        val here = screen
        screen = Screen.Diagnostics(returnTo = if (here is Screen.Diagnostics) here.returnTo else here)
    }

    fun closeDiagnostics(from: Screen.Diagnostics) {
        screen = from.returnTo
    }

    fun clearDiagnostics() {
        graph.diagnostics.clear()
    }

    /** A line for logcat (redacted) and for the Diagnostics screen (as is). */
    private fun note(message: String) {
        log(message)
        graph.diagnostics.note(message)
    }

    // --- The app in the background ----------------------------------------

    /** Lets go of the stream: many accounts may have only one. */
    fun onBackground() {
        resumeOnForeground = player.channel
        player.stopPlayback()
    }

    fun onForeground() {
        val channel = resumeOnForeground ?: return
        resumeOnForeground = null
        if (session != null) player.play(channel)
    }

    // ----------------------------------------------------------------------

    fun showToast(text: String) {
        toast = text
        toastJob?.cancel()
        toastJob = viewModelScope.launch {
            delay(3_000)
            toast = null
        }
    }

    private fun newPlayer() = PlayerController(
        context = getApplication(),
        source = StreamSource { channel ->
            session?.portal?.streamUrl(channel) ?: Result.failure(PortalException(PortalError.Malformed("no session")))
        },
        scope = viewModelScope,
        forceSoftwareDecoder = graph.settings.forceSoftwareDecoder,
        log = ::note,
    )

    override fun onCleared() {
        player.release()
    }
}
