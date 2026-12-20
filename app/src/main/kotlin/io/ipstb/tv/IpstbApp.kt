package io.ipstb.tv

import android.app.Application
import android.content.Context
import android.util.Log
import io.ipstb.catalog.CatalogStore
import io.ipstb.catalog.RoomCatalogStore
import io.ipstb.profiles.DataStoreProfileRepository
import io.ipstb.profiles.ProfileRepository
import io.ipstb.stalker.DiagnosticsLog
import io.ipstb.stalker.HttpClient
import io.ipstb.stalker.OkHttpTransport
import io.ipstb.stalker.RecordingHttpClient
import io.ipstb.stalker.Redact
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

class IpstbApp : Application() {
    val graph: AppGraph by lazy { AppGraph(this) }
}

/** The app's long-lived pieces, made once. DataStore and Room each want one instance per file. */
class AppGraph(context: Context) {
    /** Where the stores do their work; cancelled only by [close]. */
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    val profiles: ProfileRepository = DataStoreProfileRepository.create(context, scope)
    val catalog: CatalogStore = RoomCatalogStore.create(context)
    /** What the app said to portals and heard back, for the Diagnostics screen. */
    val diagnostics = DiagnosticsLog()
    val http: HttpClient = RecordingHttpClient(OkHttpTransport(), diagnostics)
    val settings = AppSettings(context)

    /** Lets go of the stores. The process never needs this; a test that starts the app again does. */
    fun close() {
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
    Log.i("ipstb", Redact.text(message))
}
