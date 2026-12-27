package io.cobalt.tv

import android.app.Application
import android.content.Context
import android.os.Build
import android.util.Log
import coil.ImageLoader
import coil.ImageLoaderFactory
import io.cobalt.catalog.CatalogStore
import io.cobalt.catalog.RoomCatalogStore
import io.cobalt.profiles.DataStoreProfileRepository
import io.cobalt.profiles.ProfileRepository
import io.cobalt.stalker.DiagnosticsLog
import io.cobalt.stalker.HttpClient
import io.cobalt.stalker.OkHttpTransport
import io.cobalt.stalker.RecordingHttpClient
import io.cobalt.stalker.Redact
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import io.cobalt.stalker.StalkerPortal
import io.cobalt.transfers.FileTransferStore
import io.cobalt.tv.browse.CategoryBook
import io.cobalt.tv.browse.FrameStore
import io.cobalt.tv.browse.KeyValue
import io.cobalt.tv.browse.PrefsKeyValue
import io.cobalt.tv.browse.RecentChannels
import io.cobalt.tv.browse.ResumeBook
import io.cobalt.tv.browse.ViewChoices
import io.cobalt.transfers.SourceProbe
import io.cobalt.transfers.TransferManager
import io.cobalt.tv.save.KeystoreSecrets
import io.cobalt.tv.save.PortalHub
import io.cobalt.tv.save.PortalLinks
import io.cobalt.tv.save.LocalPlace
import io.cobalt.tv.save.LocalPlaces
import io.cobalt.tv.save.SaveToSettings
import io.cobalt.transfers.Place
import io.cobalt.transfers.tryPlace
import android.os.Environment
import io.cobalt.tv.save.TransferService
import io.cobalt.tv.save.PlayedFile
import io.cobalt.tv.save.VpsSettings
import io.cobalt.vps.Mirrored
import io.cobalt.vps.Named
import io.cobalt.vps.Router
import io.cobalt.vps.VpsProxy
import io.cobalt.webdav.Share
import io.cobalt.webdav.ShareInfo
import io.cobalt.webdav.WebDavClient
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.File
import java.util.TimeZone
import java.util.concurrent.TimeUnit

class CobaltApp : Application(), ImageLoaderFactory {
    val graph: AppGraph by lazy { AppGraph(this) }

    override fun onCreate() {
        super.onCreate()
        // Whatever was being saved when the app last stopped is picked up again.
        graph.startSaving(this)
    }

    /** Logos and posters come from the portals' servers too, and go the way everything else does. */
    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this).okHttpClient { graph.pictures }.build()
}

/** The app's long-lived pieces, made once. DataStore and Room each want one instance per file. */
class AppGraph(context: Context) {
    /** Where the stores do their work; cancelled only by [close]. */
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    val profiles: ProfileRepository = DataStoreProfileRepository.create(context, scope)
    val catalog: CatalogStore = RoomCatalogStore.create(context)
    /** What the app said to portals and heard back, for the Diagnostics screen. */
    val diagnostics = DiagnosticsLog()

    /**
     * The one way out to the portals: their API, streams and pictures all go
     * by it, straight from here or by the VPS. The share does not: it is at home.
     */
    val router = Router()
    val http: HttpClient = RecordingHttpClient(OkHttpTransport(router.route(OkHttpTransport.defaultClient())), diagnostics)
    val settings = AppSettings(context)

    /** How the user likes their lists set out: kept here, as the portal has nowhere to. */
    private val places: KeyValue = PrefsKeyValue(context.getSharedPreferences("browse", Context.MODE_PRIVATE), prefix = "")

    /** The categories pinned to the top of each list, and the ones hidden from it. */
    val categories = CategoryBook(places)

    /** The channels watched last on each portal, and the list it was left on. */
    val recents = RecentChannels(places)

    /** The films and episodes left part-way on each portal, and where. */
    val resume = ResumeBook(places)

    /** Which of two ways the guide and the library were last looked at. */
    val views = ViewChoices(places)

    /** A still of each channel watched, for its tile and its category's. */
    val frames = FrameStore(File(context.filesDir, "frames"))

    // --- Saving: films, folders and recordings, sent as they are read.

    /** Where to save: a share and its password, or a folder on this device. */
    val saveTo = SaveToSettings(context.getSharedPreferences("settings", Context.MODE_PRIVATE), KeystoreSecrets())

    /** The portal sessions transfers use: the one on screen, or their own. */
    val portals = PortalHub(
        profile = { profiles.get(it) },
        open = { StalkerPortal(it.portalConfig(TimeZone.getDefault().id), http, log = ::note) },
        log = ::note,
    )

    /** The share: straight from here. No limit on a whole call, which may run for hours. */
    private val direct: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    /** The portals' stream servers, for the player and for saving. */
    val streams: OkHttpClient = router.route(direct)
    val pictures: OkHttpClient = router.route(OkHttpClient())

    /**
     * Going by a VPS. Made before anything can be fetched (nothing here has
     * asked for anything yet), so that nothing goes out ahead of it.
     */
    val vps = VpsProxy(
        scope = scope,
        router = router,
        store = VpsSettings(context.getSharedPreferences("vps", Context.MODE_PRIVATE), KeystoreSecrets("cobalt.vps")),
        mirrored = {
            profiles.profiles.first().map {
                Mirrored(it.id, it.name, it.portalUrl, it.mac, it.model, it.serial.orEmpty(), it.deviceId.orEmpty(), it.deviceId2.orEmpty(), it.signature.orEmpty())
            }
        },
        portals = { profiles.profiles.first().map { Named(it.name, it.portalConfig(TimeZone.getDefault().id)) } },
        version = BuildConfig.VERSION_NAME,
        timezone = { TimeZone.getDefault().id },
        keyName = "cobalt-tv@" + Build.MODEL.orEmpty().replace(Regex("[^A-Za-z0-9._-]+"), "-").trim('-').ifEmpty { "android" },
        turned = { scope.launch { portals.release() } },
        log = ::note,
        played = PlayedFile(File(context.filesDir, "vps-played.json")),
    )

    /** What a link leads to: how long the file is, and of what kind. */
    val probe = SourceProbe(streams)

    val transfers = TransferManager(
        scope = scope,
        store = FileTransferStore(File(context.filesDir, "transfers.json")),
        links = PortalLinks(portals),
        place = saveTo::place,
        http = streams,
        log = ::note,
        shareHttp = direct,
    )

    /** Tries [place] out, the way saving a file goes: a small file is written into it, and removed. */
    suspend fun testPlace(place: Place): Result<ShareInfo> = runCatching { tryPlace(place, direct) }

    private val app: Context = context.applicationContext

    /** The folders on this device there are to save to. */
    fun localPlaces(): List<LocalPlace> = LocalPlaces.offered(
        downloads = runCatching { Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS) }.getOrNull(),
        appFolders = runCatching { app.getExternalFilesDirs(null).toList<File?>() }.getOrDefault(emptyList()),
        sdk = Build.VERSION.SDK_INT,
    )

    /**
     * Resumes what was being saved, and from now on keeps the background
     * service up whenever something is.
     */
    fun startSaving(context: Context) {
        transfers.start()
        scope.launch(Dispatchers.Main.immediate) {
            transfers.jobs.map { jobs -> jobs.any { it.active } }.distinctUntilChanged().collect { saving ->
                if (saving) TransferService.start(context)
            }
        }
    }

    private fun note(message: String) {
        log(message)
        diagnostics.note(message)
    }

    /** Lets go of the stores. The process never needs this; a test that starts the app again does. */
    fun close() {
        vps.close()
        scope.cancel()
    }
}

/** Settings that are the TV's, not a portal's. */
class AppSettings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var forceSoftwareDecoder: Boolean
        get() = prefs.getBoolean("force_software_decoder", false)
        set(value) = prefs.edit().putBoolean("force_software_decoder", value).apply()
}

/** Logs with MACs, tokens and stream queries taken out. */
fun log(message: String) {
    Log.i("cobalt", Redact.text(message))
}
