package io.cobalt.tv

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import android.app.Application
import android.graphics.Bitmap
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.cobalt.catalog.ChannelRepository
import io.cobalt.catalog.EpgRepository
import io.cobalt.player.PlaybackState
import io.cobalt.player.PlayerController
import io.cobalt.player.StreamSource
import io.cobalt.profiles.Profile
import io.cobalt.profiles.ProfileDraft
import io.cobalt.player.item
import io.cobalt.stalker.Catchup
import io.cobalt.stalker.Channel
import io.cobalt.stalker.Programme
import io.cobalt.stalker.MediaCategory
import io.cobalt.stalker.MediaItem
import io.cobalt.stalker.MediaLibrary
import io.cobalt.stalker.MediaSection
import io.cobalt.stalker.Playable
import io.cobalt.stalker.DiagnosticsLog
import io.cobalt.stalker.Genre
import io.cobalt.stalker.PortalError
import io.cobalt.stalker.PortalException
import io.cobalt.stalker.PortalUrl
import io.cobalt.stalker.StalkerPortal
import io.cobalt.stalker.portalError
import io.cobalt.transfers.Origin
import io.cobalt.transfers.TransferJob
import io.cobalt.tv.browse.CategoryBook
import io.cobalt.tv.browse.CategoryEntry
import io.cobalt.tv.browse.CategoryPrefs
import io.cobalt.tv.browse.BrowseLevel
import io.cobalt.tv.browse.CategoryShelf
import io.cobalt.tv.browse.EpisodeOrder
import io.cobalt.tv.browse.Left
import io.cobalt.tv.browse.Neighbours
import io.cobalt.tv.browse.RecentChannels
import io.cobalt.tv.browse.Still
import io.cobalt.tv.browse.blank
import io.cobalt.tv.browse.covers
import io.cobalt.tv.browse.Resume
import io.cobalt.tv.browse.ResumeBook
import io.cobalt.tv.save.DownloadPlan
import io.cobalt.tv.save.DownloadPlanner
import io.cobalt.tv.save.PlanTarget
import io.cobalt.tv.save.LocalPlace
import io.cobalt.tv.save.PlaceText
import io.cobalt.tv.save.SaveKind
import io.cobalt.tv.save.SaveTo
import io.cobalt.tv.save.Sizes
import io.cobalt.tv.save.recordingJob
import io.cobalt.webdav.DavException
import io.cobalt.tv.browse.NarrowedLibrary
import io.cobalt.tv.browse.Replays
import io.cobalt.tv.browse.Restriction
import io.cobalt.vps.Control
import io.cobalt.vps.PolicyCategory
import io.cobalt.vps.Scope
import io.cobalt.vps.VpsProxy
import io.cobalt.vps.VpsStatus
import io.cobalt.vps.Ways
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.time.ZoneId
import java.util.TimeZone
import java.util.UUID

/** A portal the app is logged in to, and what hangs off it. */
class ActiveSession(
    val profile: Profile,
    val portal: StalkerPortal,
    val channels: ChannelRepository,
    val epg: EpgRepository,
    val endpoint: String,
    val favourites: FavouritesBook = FavouritesBook(portal),
) {
    val host: String = PortalUrl.normalize(profile.portalUrl)?.substringAfter("://") ?: profile.portalUrl
    val cleartext: Boolean = endpoint.startsWith("http://")
}

/** What is asked over whatever screen is showing, before something is saved. */
sealed interface SaveDialog {
    /** A download's preview: how many files, how much. The plan is [AppViewModel.downloadPlan]. */
    data object Download : SaveDialog

    /** How long to record [channel] for. */
    data class Record(val channel: Channel) : SaveDialog

    /** There is nowhere to save to yet. */
    data object NoShare : SaveDialog
}

/** How trying the place to save to went. */
sealed interface ShareTest {
    data object Idle : ShareTest
    data object Testing : ShareTest

    /** A test file was written there and removed. [line] says so, in the words for that kind of place. */
    data class Ok(val line: String) : ShareTest
    data class Failed(val message: String) : ShareTest
}

/** A list of categories that can be set out to taste: the live genres, or a media section's. */
sealed interface CategoryList {
    data object Live : CategoryList
    data class Media(val section: MediaSection) : CategoryList
}

/** What the film player knows of what it is playing, besides the picture. */
data class MediaContext(
    /** What it belongs to: "Harbour Lights · Season 1"; empty for a film. */
    val under: String = "",
    /** The episodes before and after it, once they are known. */
    val neighbours: Neighbours = Neighbours(),
)

/** Whether the channel list is being fetched, and how the last fetch went. */
sealed interface CatalogStatus {
    data object Idle : CatalogStatus
    data object Updating : CatalogStatus
    data class Failed(val error: PortalError) : CatalogStatus
}

@OptIn(ExperimentalCoroutinesApi::class)
class AppViewModel(app: Application) : AndroidViewModel(app) {

    private val graph = (app as CobaltApp).graph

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

    /** On a phone, live TV as the wall of categories, or the channels of the one chosen from it. */
    var liveLevel: BrowseLevel by mutableStateOf(BrowseLevel.WALL)
        private set

    /** On a phone, the library's section as the wall of its categories, or the titles of the one chosen. */
    var mediaLevel: BrowseLevel by mutableStateOf(BrowseLevel.WALL)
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

    /**
     * The channels of the genre on show: what Up and Down step through.
     * "All" leaves out the channels of hidden genres; the favourites are in
     * channel order, the recent ones newest first.
     */
    val channelsInGenre: StateFlow<List<Channel>> =
        snapshotFlow { session to selectedGenreId }
            .flatMapLatest { (s, genre) ->
                when {
                    s == null -> flowOf(emptyList())
                    genre == FavouritesBook.GENRE_ID ->
                        combine(channelsOf(s), s.favourites.ids) { all, ids -> all.filter { it.id in ids.toSet() } }
                    genre == RecentChannels.GENRE_ID ->
                        combine(channelsOf(s), graph.recents.ids(s.profile.id)) { all, ids ->
                            val byId = all.associateBy { it.id }
                            ids.mapNotNull(byId::get)
                        }
                    genre == Genre.ALL ->
                        combine(channelsOf(s), graph.categories.prefs(CategoryBook.liveScope(s.profile.id))) { all, prefs ->
                            if (prefs.hidden.isEmpty()) all else all.filter { it.genreId !in prefs.hidden }
                        }
                    else -> channelsOf(s, genre)
                }
            }
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** The favourite channels' ids, as the portal keeps them. */
    val favouriteIds: StateFlow<List<String>> =
        snapshotFlow { session }
            .flatMapLatest { s -> s?.favourites?.ids ?: flowOf(emptyList()) }
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Every channel: what the number keys look up. */
    private val allChannels: StateFlow<List<Channel>> =
        snapshotFlow { session }
            .flatMapLatest { s -> s?.let(::channelsOf) ?: flowOf(emptyList()) }
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /**
     * The live genres as the list of them shows them: All, the favourites
     * and the channels watched last (once there are some), then the pinned
     * genres, then the rest, each with how many channels it holds.
     */
    val liveShelf: StateFlow<CategoryShelf> =
        snapshotFlow { session }
            .flatMapLatest { s ->
                if (s == null) return@flatMapLatest flowOf(CategoryShelf())
                combine(
                    genresOf(s),
                    channelsOf(s),
                    s.favourites.ids,
                    graph.recents.ids(s.profile.id),
                    graph.categories.prefs(CategoryBook.liveScope(s.profile.id)),
                ) { genres, channels, favourites, recent, prefs -> liveShelf(genres, channels, favourites, recent, prefs) }
            }
            .stateIn(viewModelScope, SharingStarted.Eagerly, CategoryShelf())

    /** The stills kept of the open portal's channels, by channel id: what each was showing when it was watched last. */
    val stills: StateFlow<Map<String, Still>> =
        snapshotFlow { session }
            .flatMapLatest { s -> s?.let { graph.frames.stills(it.profile.id) } ?: flowOf(emptyMap()) }
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    /** The still for each live genre's tile, by genre id: that of the channel watched last in it. */
    val liveCovers: StateFlow<Map<String, Still>> =
        snapshotFlow { session }
            .flatMapLatest { s ->
                if (s == null) return@flatMapLatest flowOf(emptyMap())
                combine(
                    graph.frames.stills(s.profile.id),
                    graph.recents.ids(s.profile.id),
                    channelsOf(s),
                    s.favourites.ids,
                    graph.categories.prefs(CategoryBook.liveScope(s.profile.id)),
                ) { stills, recent, channels, favourites, prefs ->
                    val byId = channels.associateBy { it.id }
                    val starred = favourites.toSet()
                    covers(recent, { it in stills }, { liveLists(byId[it], starred, prefs.hidden) })
                        .mapNotNull { (list, id) -> stills[id]?.let { list to it } }
                        .toMap()
                }
            }
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    /**
     * [picture] is what the channel playing shows now: it is kept as that
     * channel's still, unless nothing is playing, it is not a channel, or
     * the picture is only black.
     */
    fun keepStill(picture: Bitmap) {
        val s = session ?: return
        val channel = (player.state.value as? PlaybackState.Playing)?.item as? Channel ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val pixels = IntArray(picture.width * picture.height)
            picture.getPixels(pixels, 0, picture.width, 0, 0, picture.width, picture.height)
            if (blank(pixels)) return@launch
            val jpeg = ByteArrayOutputStream().also { picture.compress(Bitmap.CompressFormat.JPEG, 60, it) }.toByteArray()
            graph.frames.keep(s.profile.id, channel.id, jpeg)
        }
    }

    /** Whether the genres have come from the cache or the portal yet: until then nothing is known to be missing. */
    private var genresKnown = false

    private var connectJob: Job? = null
    /** The catalog fetches of the open session, cancelled with it. */
    private val sessionJobs = mutableListOf<Job>()
    private var numberJob: Job? = null
    private var toastJob: Job? = null
    private val numberEntry = ChannelNumberEntry()
    private var previousChannel: Channel? = null
    private var resumeOnForeground: Playable? = null

    /**
     * Where a catch-up programme, a song or a track was left, by id, to start
     * there next time, for as long as the portal is open. Films and episodes
     * are kept on the device instead ([resume]).
     */
    private val positions = HashMap<String, Long>()

    /** The films and episodes left part-way on the open portal, the one left last first. */
    val resume: StateFlow<List<Resume>> =
        snapshotFlow { session }
            .flatMapLatest { s -> s?.let { graph.resume.entries(it.profile.id) } ?: flowOf(emptyList()) }
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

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
            graph.categories.forget(profile.id)
            graph.recents.forget(profile.id)
            graph.resume.forget(profile.id)
            withContext(Dispatchers.IO) { graph.frames.forget(profile.id) }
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
            // What is being saved from this portal goes through this session from now on.
            graph.portals.lend(profile.id, portal)
            // Back on the list of channels this portal was left on.
            genresKnown = false
            val leftOn = graph.recents.lastList(profile.id)
            selectedGenreId = leftOn ?: Genre.ALL
            liveLevel = BrowseLevel.startsOn(leftOn)
            screen = Screen.Browse
            val firstFetch = viewModelScope.launch { refreshCatalog(s, force = true) }
            sessionJobs += firstFetch
            sessionJobs += viewModelScope.launch {
                s.favourites.load().portalError()?.let { note("Fetching favourites failed: $it") }
            }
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
        val channel = channelsOf(s).first().firstOrNull { it.id == id }
            ?: run {
                firstFetch.join()
                channelsOf(s).first().firstOrNull { it.id == id }
            }
            ?: return
        if (session === s && player.item == null) player.play(channel)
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
        library = null
        guide = null
        grid = null
        search = null
        neighboursJob?.cancel()
        mediaContext = MediaContext()
        account = null
        positions.clear()
        catalogStatus = CatalogStatus.Idle
        dismissDialog()
        categorySheet = null
        // Transfers from this portal carry on, on a session of their own.
        graph.portals.takeBack(s.portal)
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
        if (selectedGenreId == id) return
        selectedGenreId = id
        session?.let { graph.recents.setLastList(it.profile.id, id) }
    }

    /** A category chosen from a phone's wall of them: on to its channels, and the portal reopens there. */
    fun openGenre(id: String) {
        selectedGenreId = id
        session?.let { graph.recents.setLastList(it.profile.id, id) }
        liveLevel = BrowseLevel.LIST
    }

    /** Back to the wall of live TV's categories, or on to the channels of the one that was chosen. */
    fun showLiveLevel(level: BrowseLevel) {
        liveLevel = level
    }

    // --- Categories: pinned to the top, or hidden ------------------------------

    /** The list of categories being set out over the screen; null for none. */
    var categorySheet: CategoryList? by mutableStateOf(null)
        private set

    fun editCategories(list: CategoryList) {
        categorySheet = list
    }

    fun closeCategories() {
        categorySheet = null
    }

    /** What is pinned and hidden in [list] on the open portal. */
    fun categoryPrefs(list: CategoryList): StateFlow<CategoryPrefs> =
        graph.categories.prefs(scopeOf(list) ?: "")

    /** Hold OK on a category: to the top of its list, or back to its place. */
    fun togglePinned(list: CategoryList, id: String, title: String) {
        val scope = scopeOf(list) ?: return
        showToast(if (graph.categories.togglePin(scope, id)) "$title pinned to the top" else "$title unpinned")
    }

    /** Out of the list (and, for live TV, its channels out of All), or back in. */
    fun toggleHidden(list: CategoryList, id: String, title: String) {
        val scope = scopeOf(list) ?: return
        showToast(if (graph.categories.toggleHidden(scope, id)) "$title hidden" else "$title shown again")
    }

    /** A pinned category one place up ([by] below 0) or down among the pinned ones on show. */
    fun movePinned(list: CategoryList, id: String, by: Int) {
        val scope = scopeOf(list) ?: return
        val onShow = when (list) {
            CategoryList.Live -> liveShelf.value.pinned.map { it.id }
            is CategoryList.Media -> library?.ui?.value?.takeIf { it.section == list.section }?.categories?.map { it.id }.orEmpty()
        }.toSet()
        graph.categories.move(scope, id, by) { it in onShow }
    }

    /**
     * ≡ Menu: the categories of the list on show, to pick from and to set
     * out; pressed again, puts them away. Settings where there are none.
     */
    fun menu() {
        val here = screen
        when {
            categorySheet != null -> closeCategories()
            dialog != null || here is Screen.Settings -> Unit
            here == Screen.Browse || here == Screen.Player -> editCategories(CategoryList.Live)
            here is Screen.Library && here.section.hasCategories -> editCategories(CategoryList.Media(here.section))
            else -> openSettings()
        }
    }

    private fun scopeOf(list: CategoryList): String? {
        val id = session?.profile?.id ?: return null
        return when (list) {
            CategoryList.Live -> CategoryBook.liveScope(id)
            is CategoryList.Media -> CategoryBook.mediaScope(id, list.section.type)
        }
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
        // Stepping through the recent channels leaves their order be, or Up would only swap the top two.
        val recent = graph.recents.ids(s.profile.id).value
        if (selectedGenreId != RecentChannels.GENRE_ID || channel.id !in recent) graph.recents.watched(s.profile.id, channel.id)
        viewModelScope.launch { graph.profiles.setLastChannel(s.profile.id, channel.id) }
    }

    fun retry() {
        (player.item ?: player.state.value.item)?.let { player.play(it) }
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

    /** Live TV, from wherever the navigation bar is: the channel list, the last channel playing. */
    fun showLive() {
        if (screen != Screen.Browse) backToLive()
    }

    /** The media sections, at the one last open. */
    fun showLibrary() = openLibrary(library?.ui?.value?.section ?: MediaSection.VOD)

    /** Where the open channel list is in its genre: "3 of 24", for the banner. */
    fun placeInList(channel: Channel?): Pair<Int, Int>? {
        val list = channelsInGenre.value
        val at = list.indexOfFirst { it.id == channel?.id }
        return if (at < 0) null else (at + 1) to list.size
    }

    /** Stop on a phone: no more live TV, and the portal's stream slot let go, until a channel is chosen. */
    fun stopWatching() {
        player.stopPlayback()
        if (screen == Screen.Player) screen = Screen.Browse
    }

    // --- Video club, series, radio, karaoke, audio club ------------------

    /** The open session's media sections; null with no session. */
    var library: LibraryBrowser? by mutableStateOf(null)
        private set

    /** Shows [section], keeping the live channel playing underneath until something else plays. */
    fun openLibrary(section: MediaSection) {
        val s = session ?: return
        val browser = library ?: LibraryBrowser(listed(s), viewModelScope).also { library = it }
        if (browser.ui.value?.section != section) {
            browser.open(section)
            // A phone starts a section on the wall of its categories.
            mediaLevel = BrowseLevel.WALL
        }
        screen = Screen.Library(section)
    }

    /** Back on the library's top level: to live TV. */
    fun closeLibrary() = backToLive()

    /** To the channel list, the last channel playing again if something else took over. */
    private fun backToLive() {
        if (player.item !is Channel) {
            player.stopPlayback()
            session?.profile?.lastChannelId?.let { id -> allChannels.value.firstOrNull { it.id == id }?.let(player::play) }
        }
        screen = Screen.Browse
    }

    /**
     * A category of the section on show: one of the portal's, or what was
     * left part-way in the section ([ResumeBook.CATEGORY_ID]).
     */
    fun selectMediaCategory(id: String) {
        val browser = library ?: return
        val section = browser.ui.value?.section ?: return
        mediaLevel = BrowseLevel.LIST
        if (id == ResumeBook.CATEGORY_ID) {
            browser.showLocal(id, ResumeBook.CATEGORY_TITLE, leftPartWay(section))
        } else {
            browser.selectCategory(id)
        }
    }

    private fun leftPartWay(section: MediaSection): List<MediaItem> = resume.value.filter { it.item.section == section }.map { it.item }

    /** Keeps the list of what was left part-way up to date while it is the one on show; empty, it gives way. */
    private fun followResume() {
        val browser = library ?: return
        val ui = browser.ui.value ?: return
        if (ui.categoryId != ResumeBook.CATEGORY_ID) return
        val items = leftPartWay(ui.section)
        if (items.isEmpty()) {
            ui.categories.firstOrNull()?.let { browser.selectCategory(it.id) }
        } else {
            browser.showLocal(ResumeBook.CATEGORY_ID, ResumeBook.CATEGORY_TITLE, items)
        }
    }

    /** OK on something in a media list: plays it, or opens it. */
    fun activateMedia(item: MediaItem) {
        val browser = library ?: return
        val before = browser.ui.value
        val toPlay = browser.activate(item) ?: return
        // What it belongs to: the titles opened to reach it, not the category or a search.
        val opened = before?.stack?.drop(1)?.filterNot { it.found }?.joinToString(" · ") { it.title }.orEmpty()
        val kept = resume.value.firstOrNull { it.item.id == toPlay.id }
        playMedia(toPlay, under = opened.ifEmpty { kept?.under.orEmpty() }, shown = before?.top)
    }

    /** Plays [item] full screen. [shown] is the list it was picked from, where its neighbours are looked for first. */
    fun playMedia(item: MediaItem, under: String = "", shown: Level? = null) {
        playFullScreen(item, under)
        findNeighbours(item, shown)
    }

    /** What the film player is playing belongs to, and what plays before and after it. */
    var mediaContext: MediaContext by mutableStateOf(MediaContext())
        private set

    private var neighboursJob: Job? = null

    private fun findNeighbours(item: MediaItem, shown: Level?) {
        neighboursJob?.cancel()
        val s = session ?: return
        if (!EpisodeOrder.inRun(item)) return
        neighboursJob = viewModelScope.launch {
            val found = EpisodeOrder(s.portal).around(item, shown?.items.orEmpty(), shown?.done == true)
            if (player.state.value.item?.id == item.id) mediaContext = mediaContext.copy(neighbours = found)
        }
    }

    /**
     * The episode after the one in the film player ([step] above 0), or the
     * one before it, in its place. False where there is none.
     */
    fun stepEpisode(step: Int): Boolean {
        if (screen !is Screen.MediaPlayer) return false
        val to = (if (step > 0) mediaContext.neighbours.next else mediaContext.neighbours.previous) ?: return false
        rememberPosition()
        mediaContext = MediaContext(mediaContext.under)
        start(to, again = true)
        findNeighbours(to, library?.ui?.value?.top)
        return true
    }

    /** Plays a film, episode or catch-up programme full screen, from where it was left. */
    private fun playFullScreen(item: Playable, under: String = "") {
        val from = screen.takeUnless { it is Screen.MediaPlayer } ?: return
        start(item)
        mediaContext = MediaContext(under)
        screen = Screen.MediaPlayer(from)
    }

    /** Opens [item] from where it was left, unless it is what is playing already and [again] is not asked. */
    private fun start(item: Playable, again: Boolean = false) {
        val state = player.state.value
        if (!again && player.item?.id == item.id && state !is PlaybackState.Failed && state !is PlaybackState.Ended) return
        player.play(item)
        leftAt(item)?.let { resumeAt(item, it) }
    }

    /** Back from the film player: remembers where it was left, and stops it. */
    fun closeMediaPlayer(from: Screen.MediaPlayer) {
        rememberPosition()
        neighboursJob?.cancel()
        player.stopPlayback()
        screen = from.returnTo
    }

    /** Whether where [item] is left is kept on the device: a film or an episode. */
    private fun kept(item: Playable): Boolean = item is MediaItem && item.section in ResumeBook.SECTIONS

    private fun leftAt(item: Playable): Long? {
        val s = session ?: return null
        return if (kept(item)) graph.resume.position(s.profile.id, item.id) else positions[item.id]
    }

    private fun rememberPosition() {
        val item = player.item ?: return
        if (item.isLive) return
        val (at, length) = player.position()
        val s = session
        if (item is MediaItem && kept(item) && s != null) {
            graph.resume.left(s.profile.id, item, at, length, mediaContext.under, System.currentTimeMillis())
            return
        }
        when (Left.of(at, length)) {
            // At the end counts as watched: next time starts from the top.
            Left.FINISHED -> positions.remove(item.id)
            Left.PART_WAY -> positions[item.id] = at
            Left.BARELY_STARTED -> Unit
        }
    }

    /** Seeks to [at] once [item] is playing, unless something else is by then. */
    private fun resumeAt(item: Playable, at: Long) {
        viewModelScope.launch {
            val state = player.state.first { it is PlaybackState.Playing || it is PlaybackState.Failed || it.item?.id != item.id }
            if (state is PlaybackState.Playing && state.item.id == item.id) {
                player.seekTo(at)
                showToast("Resumed at ${formatPosition(at)}")
            }
        }
    }

    // --- Favourites ---------------------------------------------------------

    /** Hold OK on a channel: adds it to the favourites, or takes it out. */
    fun toggleFavourite(channel: Channel) {
        val s = session ?: return
        viewModelScope.launch {
            val result = s.favourites.toggle(channel.id)
            showToast(
                when (result.getOrNull()) {
                    true -> "★ ${channel.name} added to favourites"
                    false -> "${channel.name} taken out of favourites"
                    null -> "The portal did not save the favourite"
                },
            )
            result.portalError()?.let { note("Saving favourites failed: $it") }
        }
    }

    // --- The full guide and catch-up ---------------------------------------

    var guide: GuideBrowser? by mutableStateOf(null)
        private set

    /** Every channel's next few hours at once, for the guide as a grid. */
    var grid: GridGuide? by mutableStateOf(null)
        private set

    /**
     * The guide as every channel against the clock (true) or one channel's
     * day (false), as last chosen; null until it is, when the screen shows
     * what suits it.
     */
    var guideGrid: Boolean? by mutableStateOf(graph.views.guideGrid)
        private set

    fun showGuideGrid(on: Boolean) {
        guideGrid = on
        graph.views.guideGrid = on
    }

    /** One channel's day, from its row of the grid. */
    fun showChannelDay(channel: Channel) {
        guide?.show(channel)
        showGuideGrid(false)
    }

    /** The library's titles as a wall of posters or a list, as last chosen; null until it is. */
    var posterWall: Boolean? by mutableStateOf(graph.views.posterWall)
        private set

    fun showPosterWall(on: Boolean) {
        posterWall = on
        graph.views.posterWall = on
    }

    /** Back to the wall of the section's categories, on a phone. */
    fun showMediaWall() {
        mediaLevel = BrowseLevel.WALL
    }

    /** A phone's channels as tiles or a list, as last chosen; null until it is. */
    var channelTiles: Boolean? by mutableStateOf(graph.views.channelTiles)
        private set

    fun showChannelTiles(on: Boolean) {
        channelTiles = on
        graph.views.channelTiles = on
    }

    /** The guide, at [channel], or at the channel playing, or the first in the list. */
    fun openGuide(channel: Channel? = null) {
        val s = session ?: return
        val browser = guide ?: GuideBrowser(s.portal, viewModelScope).also { guide = it }
        if (grid == null) grid = GridGuide(s.portal, viewModelScope)
        val at = channel ?: player.channel ?: guide?.ui?.value?.channel ?: channelsInGenre.value.firstOrNull() ?: allChannels.value.firstOrNull() ?: return
        browser.show(at)
        screen = Screen.Guide
    }

    fun closeGuide() = backToLive()

    /** OK on a programme: live if it is on, played back if it is over and kept. */
    fun activateProgramme(channel: Channel, programme: Programme) {
        when (val action = GuideAction.of(programme, System.currentTimeMillis(), channel.catchupDays > 0)) {
            GuideAction.WatchLive -> watch(channel)
            GuideAction.PlayBack -> playCatchup(channel, programme)
            is GuideAction.NotYet -> showToast("Starts at ${TimeText().clock(action.startsAt)}")
            GuideAction.Gone -> showToast(if (channel.catchupDays > 0) "This programme was not kept" else "${channel.name} has no catch-up")
        }
    }

    /** Hold OK on a programme under way: from its start, if the channel keeps it. */
    fun playFromStart(channel: Channel, programme: Programme) {
        if (channel.catchupDays > 0 && programme.replayable(System.currentTimeMillis())) {
            playCatchup(channel, programme)
        } else {
            activateProgramme(channel, programme)
        }
    }

    private fun playCatchup(channel: Channel, programme: Programme) {
        playFullScreen(Catchup(channel, programme))
    }

    // --- Search -------------------------------------------------------------

    var search: SearchModel? by mutableStateOf(null)
        private set

    fun openSearch() {
        val s = session ?: return
        if (search == null) search = SearchModel({ allChannels.value }, listed(s), viewModelScope)
        screen = Screen.Search
    }

    fun closeSearch() = backToLive()

    /** OK on a film found: plays it. On a series: opens it in the series section. */
    fun openFound(item: MediaItem) {
        val s = session ?: return
        if (item.playable) return playMedia(item)
        val browser = library ?: LibraryBrowser(listed(s), viewModelScope).also { library = it }
        browser.search(item.section, search?.ui?.value?.query ?: item.title)
        browser.activate(item)
        screen = Screen.Library(item.section)
    }

    /** The account as the portal describes it, for Settings; null until asked or on failure. */
    var account: List<Pair<String, String>>? by mutableStateOf(null)
        private set

    fun loadAccount() {
        val s = session ?: return
        viewModelScope.launch { account = s.portal.accountInfo().getOrNull() ?: emptyList() }
    }

    // --- Saving: to a share, or to a folder on this device ----------------

    /** Everything being saved, waiting, and done, newest last. */
    val transfers: StateFlow<List<TransferJob>> = graph.transfers.jobs

    /** Where files are saved, as set in Settings. */
    val saveTo: StateFlow<SaveTo> = graph.saveTo.current

    /** What is asked over the screen: a download's preview, how long to record. Null for nothing. */
    var dialog: SaveDialog? by mutableStateOf(null)
        private set

    private val planner = DownloadPlanner(
        probe = { stream -> runCatching { graph.probe.probe(stream) }.getOrNull() },
        scope = viewModelScope,
    )

    /** The download being previewed, filling in as its files are found and sized. */
    val downloadPlan: StateFlow<DownloadPlan?> = planner.plan

    /** How the last test of the save-to address went. */
    var shareTest: ShareTest by mutableStateOf(ShareTest.Idle)
        private set

    private var shareTestJob: Job? = null

    /** Hold OK on a title: a film or episode, or a series, season or album and all it holds. */
    fun planDownload(item: MediaItem) {
        if (item.section.live) return showToast("${item.section.title} is live: there is no file to save")
        // From a list in the library, under what was opened to reach it; from search, on its own.
        val under = library?.ui?.value?.takeIf { screen is Screen.Library }?.opened.orEmpty()
        plan(PlanTarget.Item(item, under), item.section)
    }

    /** Everything in the list on show: a category, a series' seasons, a season's episodes. */
    fun planDownloadAll() {
        val ui = library?.ui?.value ?: return
        if (ui.section.live) return showToast("${ui.section.title} is live: there is no file to save")
        val level = ui.top
        val under = ui.opened
        plan(
            if (level.local) PlanTarget.Items(level.title, level.items, under) else PlanTarget.Listing(level.title, level.query, under),
            ui.section,
        )
    }

    private fun plan(target: PlanTarget, section: MediaSection) {
        val s = session ?: return
        if (graph.saveTo.place() == null) {
            dialog = SaveDialog.NoShare
            return
        }
        planner.start(s.portal, target, section)
        dialog = SaveDialog.Download
    }

    /** Download, on the preview: queues every file found. */
    fun confirmDownload() {
        val s = session ?: return
        val plan = downloadPlan.value?.takeIf { it.ready } ?: return
        val jobs = plan.jobs(s.profile.id, System.currentTimeMillis()) { UUID.randomUUID().toString() }
        graph.transfers.enqueue(jobs)
        dismissDialog()
        showToast(if (jobs.size == 1) "Saving ${jobs.first().title}" else "Saving ${jobs.size} files")
    }

    /** Record, in the player: asks for how long. */
    fun askRecord(channel: Channel? = player.channel) {
        channel ?: return
        dialog = if (graph.saveTo.place() == null) SaveDialog.NoShare else SaveDialog.Record(channel)
    }

    /** Records [channel] from now for [minutes], whatever the app is doing meanwhile. */
    fun record(channel: Channel, minutes: Int) {
        val s = session ?: return
        val job = recordingJob(channel, s.profile.id, minutes, System.currentTimeMillis(), ZoneId.systemDefault(), UUID.randomUUID().toString())
        graph.transfers.enqueue(listOf(job))
        dismissDialog()
        showToast("● Recording ${channel.name} for ${Sizes.minutes(minutes)}")
    }

    /** The recording of [channel] under way, if there is one. */
    fun recordingOf(channel: Channel?, jobs: List<TransferJob>): TransferJob? =
        jobs.firstOrNull { it.active && (it.origin as? Origin.Live)?.channelId == channel?.id && it.profileId == session?.profile?.id }

    fun dismissDialog() {
        planner.cancel()
        dialog = null
    }

    fun openTransfers() {
        dismissDialog()
        val here = screen
        screen = Screen.Transfers(returnTo = if (here is Screen.Transfers) here.returnTo else here)
    }

    fun closeTransfers(from: Screen.Transfers) {
        screen = from.returnTo
    }

    /** Gives a transfer up: what the share holds of it is dropped. */
    fun cancelTransfer(job: TransferJob) = graph.transfers.cancel(job.id)

    /** Ends a recording now, keeping what has been recorded. */
    fun stopRecording(job: TransferJob) = graph.transfers.stop(job.id)

    fun retryTransfer(job: TransferJob) = graph.transfers.retry(job.id)

    fun removeTransfer(job: TransferJob) = graph.transfers.remove(job.id)

    fun clearFinishedTransfers() = graph.transfers.clearFinished()
    fun clearFailedTransfers() = graph.transfers.clearFailed()

    /** Gives up every file that is waiting, under way or paused. Recordings are left alone. */
    fun cancelAllTransfers() = graph.transfers.cancelAll()

    /** Sets every file that is waiting or under way aside, with what the share holds of it kept. */
    fun pauseAllTransfers() = graph.transfers.pauseAll()

    /** Has every paused file wait its turn again. */
    fun resumeAllTransfers() = graph.transfers.resumeAll()

    /** Saves to the share at [url] from here on, opened as [user] if one is given, and tries it out. */
    fun setSaveTo(url: String, password: String, user: String = "") {
        graph.saveTo.set(url, password, user)
        testSaveTo()
    }

    /** Saves to the folder at [dir] on this device from here on, and tries it out. */
    fun setSaveFolder(dir: String) {
        graph.saveTo.setFolder(dir)
        testSaveTo()
    }

    /** The folders on this device there are to save to. */
    fun localPlaces(): List<LocalPlace> = graph.localPlaces()

    /** The person did not let the app write to the device's storage. Nothing is changed. */
    fun saveFolderRefused() {
        shareTestJob?.cancel()
        shareTest = ShareTest.Failed("Cobalt TV was not allowed to write to this device's storage, so nothing can be saved there.")
    }

    /** Tries the place out the way saving goes: a small file is written into it, and removed. */
    fun testSaveTo() {
        shareTestJob?.cancel()
        val place = graph.saveTo.place() ?: run {
            val kept = saveTo.value
            shareTest = if (kept.kind == SaveKind.SHARE && kept.url.isNotBlank()) {
                ShareTest.Failed("That is not an address. It looks like http://192.168.1.20:8123/dav/")
            } else {
                ShareTest.Idle
            }
            return
        }
        shareTest = ShareTest.Testing
        shareTestJob = viewModelScope.launch {
            val result = graph.testPlace(place)
            shareTest = result.fold(
                onSuccess = { ShareTest.Ok(PlaceText.saved(place, it.whole)) },
                onFailure = { e -> ShareTest.Failed((e as? DavException)?.error?.message(place.name) ?: (e.message ?: "The test failed")) },
            )
        }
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
        val playing = player.item
        player.release()
        player = newPlayer()
        playing?.let { player.play(it) }
    }

    // --- Going by a VPS ---------------------------------------------------

    val vps: StateFlow<VpsStatus> get() = graph.vps.status

    /** Which way connections have gone since that last changed. */
    fun ways(): Ways = graph.router.ways()

    fun openVps() {
        val here = screen
        screen = Screen.Vps(returnTo = if (here is Screen.Vps) here.returnTo else here)
    }

    fun closeVps(from: Screen.Vps) {
        screen = from.returnTo
    }

    /** Does something about the VPS. Away from the screen's thread: it writes, and hangs up on the network. */
    fun onVps(act: VpsProxy.() -> Unit) {
        viewModelScope.launch(Dispatchers.IO) { graph.vps.act() }
    }

    // --- The clients of the VPS: the primary, policies, what was watched ----

    /** The clients of the VPS, once their screen has been opened. */
    var control: ControlModel? by mutableStateOf(null)
        private set

    fun openControl() {
        val model = control ?: ControlModel(graph.vps.control, viewModelScope).also { control = it }
        model.refresh()
        val here = screen
        screen = Screen.Control(returnTo = if (here is Screen.Control) here.returnTo else here)
    }

    fun closeControl(from: Screen.Control) {
        control?.closeWatched()
        screen = from.returnTo
    }

    /**
     * The open portal as a policy can narrow it: live TV and each section of
     * the library with categories, every one of them, whatever policy this
     * device is under. Null with no portal open.
     */
    suspend fun ruledPortal(): RuledPortal? {
        val s = session ?: return null
        val live = portalGenres.value
        val sections = listOf(RuledSection(Control.LIVE, "Live TV", live.filter { it.id != Genre.ALL }.map { PolicyCategory(it.id, it.title) })) +
            MediaSection.entries.filter { it.hasCategories }.map { section ->
                val all = s.portal.categories(section).getOrNull().orEmpty()
                RuledSection(section.type, section.title, all.filter { it.id != MediaCategory.ALL }.map { PolicyCategory(it.id, it.title) })
            }
        return RuledPortal(Control.portalKey(s.profile.portalUrl), s.profile.name, sections)
    }

    /** What the policy this device is under leaves of [section] of [s]'s portal, as last heard. */
    private fun scopeOf(status: VpsStatus, s: ActiveSession, section: String): Scope =
        status.control.standing?.policy?.scope(Control.portalKey(s.profile.portalUrl), section) ?: Scope.OPEN

    private fun liveScope(s: ActiveSession): Flow<Scope> = graph.vps.status.map { scopeOf(it, s, Control.LIVE) }.distinctUntilChanged()

    /** The open portal's genres, every one of them: what a policy is written from, and what a channel played is filed under. */
    private val portalGenres: StateFlow<List<Genre>> =
        snapshotFlow { session }
            .flatMapLatest { s -> s?.channels?.genres ?: flowOf(emptyList()) }
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** The channels, the genres and the library of [s] as the policy leaves them. */
    private fun channelsOf(s: ActiveSession): Flow<List<Channel>> = combine(s.channels.channels(), liveScope(s)) { all, scope -> Restriction.channels(scope, all) }
    private fun channelsOf(s: ActiveSession, genre: String): Flow<List<Channel>> =
        combine(s.channels.channels(genre), liveScope(s)) { all, scope -> Restriction.channels(scope, all) }
    private fun genresOf(s: ActiveSession): Flow<List<Genre>> = combine(s.channels.genres, liveScope(s)) { all, scope -> Restriction.genres(scope, all) }
    private fun listed(s: ActiveSession): MediaLibrary = NarrowedLibrary(s.portal, { scopeOf(graph.vps.status.value, s, it.type) })

    private val replays = Replays()

    /** Tells the VPS, if this device goes by one, what was played: once, however often its stream is opened afresh. */
    private fun report(s: ActiveSession, item: Playable) {
        if (!graph.vps.status.value.on) return
        val genres = portalGenres.value
        val played = Restriction.played(item, genres, mediaContext.under).copy(portal = s.profile.name, portalKey = Control.portalKey(s.profile.portalUrl))
        if (!replays.again(played, System.currentTimeMillis())) graph.vps.report(played)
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
        rememberPosition()
        resumeOnForeground = player.item
        player.stopPlayback()
    }

    fun onForeground() {
        // The tunnel may have died while the device slept: see now, not in half a minute.
        graph.vps.nudge()
        val item = resumeOnForeground ?: return
        resumeOnForeground = null
        if (session == null) return
        player.play(item)
        if (!item.isLive) leftAt(item)?.let { resumeAt(item, it) }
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
        source = StreamSource { item ->
            val s = session ?: return@StreamSource Result.failure(PortalException(PortalError.Malformed("no session")))
            val portal = s.portal
            when (item) {
                is Channel -> portal.streamUrl(item)
                is MediaItem -> portal.mediaStream(item)
                is Catchup -> portal.catchupStream(item)
            }.onSuccess { report(s, item) }
        },
        scope = viewModelScope,
        http = graph.streams,
        forceSoftwareDecoder = graph.settings.forceSoftwareDecoder,
        log = ::note,
    )

    /*
     * What the app does of its own accord from the moment it starts. Kept here, below every
     * property: launched from the main thread these run at once, inside the constructor, and
     * a property declared further down would not be there yet for them to read.
     */
    init {
        // A list that is no longer there (hidden, or gone from the portal) gives way to All.
        viewModelScope.launch {
            liveShelf.collect { shelf ->
                if (shelf.shown.size > 1) genresKnown = true
                if (genresKnown && session != null && shelf.find(selectedGenreId) == null) selectedGenreId = Genre.ALL
            }
        }

        // The list of what was left part-way, when it is the one on show, follows what is left.
        viewModelScope.launch { resume.collect { followResume() } }
        // Played to its end: next time it starts from the top, and it is no longer part-way.
        viewModelScope.launch {
            snapshotFlow { player }.flatMapLatest { it.state }.collect { state ->
                val done = (state as? PlaybackState.Ended)?.item ?: return@collect
                positions.remove(done.id)
                session?.let { graph.resume.drop(it.profile.id, done.id) }
            }
        }

        // Open where the user left off, as a set-top box does; or the only
        // portal there is. Settings has the way to the list, for another.
        viewModelScope.launch {
            val ids = graph.profiles.profiles.first().map { it.id }
            val id = opensAtStart(ids, graph.profiles.lastOpenedId.first()) ?: return@launch
            graph.profiles.get(id)?.let { if (screen == Screen.Profiles) connect(it) }
        }
    }

    override fun onCleared() {
        player.release()
    }
}

/**
 * The ids of the genres [channel] is in, as the list of them has them: All
 * (unless its own genre is hidden), the favourites if it is one, the
 * channels watched last, and its own. None for a channel that has gone.
 */
internal fun liveLists(channel: Channel?, favourites: Set<String>, hidden: Set<String>): List<String> {
    if (channel == null) return emptyList()
    return buildList {
        if (channel.genreId !in hidden) add(Genre.ALL)
        if (channel.id in favourites) add(FavouritesBook.GENRE_ID)
        add(RecentChannels.GENRE_ID)
        channel.genreId?.let(::add)
    }
}

/**
 * The live genres set out for the list of them. [genres] is the portal's,
 * "All" first; the favourites follow it, then the recent channels once there
 * are any. Counts are of the channels a genre holds; All's leaves out the
 * channels of hidden genres, as the list itself does.
 */
internal fun liveShelf(
    genres: List<Genre>,
    channels: List<Channel>,
    favourites: List<String>,
    recent: List<String>,
    prefs: CategoryPrefs,
): CategoryShelf {
    if (genres.isEmpty()) return CategoryShelf()
    val counts = channels.groupingBy { it.genreId }.eachCount()
    val ids = channels.mapTo(HashSet()) { it.id }
    val entries = buildList {
        add(CategoryEntry(Genre.ALL, genres.first().title, channels.count { it.genreId !in prefs.hidden }))
        add(CategoryEntry(FavouritesBook.GENRE_ID, "★ Favourites", favourites.count { it in ids }))
        val watched = recent.count { it in ids }
        if (watched > 0) add(CategoryEntry(RecentChannels.GENRE_ID, "Recent", watched))
        genres.drop(1).forEach { add(CategoryEntry(it.id, it.title, counts[it.id] ?: 0)) }
    }
    return CategoryShelf.arrange(entries, prefs, fixedIds = setOf(Genre.ALL, FavouritesBook.GENRE_ID, RecentChannels.GENRE_ID))
}

/** 1:05:09, or 4:09 under an hour. */
fun formatPosition(millis: Long): String {
    val total = millis / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val sec = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}
