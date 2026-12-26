package io.cobalt.tv

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import io.cobalt.tv.cast.CastManager
import io.cobalt.tv.ui.ControlScreen
import io.cobalt.tv.ui.VpsScreen
import io.cobalt.tv.ui.components.CastButton
import io.cobalt.tv.ui.components.LocalCast
import android.content.pm.ActivityInfo
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.flow.first
import android.view.WindowManager
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.snapshotFlow
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import io.cobalt.tv.ui.theme.Layout
import io.cobalt.tv.ui.theme.LocalLayout
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.cobalt.tv.ui.BrowseScreen
import io.cobalt.tv.ui.CategorySheets
import io.cobalt.tv.ui.channelOrNull
import io.cobalt.tv.ui.ConnectingScreen
import io.cobalt.tv.ui.DiagnosticsScreen
import io.cobalt.tv.ui.EditorScreen
import io.cobalt.tv.ui.GuideScreen
import io.cobalt.tv.ui.SearchScreen
import io.cobalt.tv.ui.LibraryScreen
import io.cobalt.tv.ui.MediaPlayerScreen
import io.cobalt.tv.ui.LoginFailedScreen
import io.cobalt.tv.ui.PlayerScreen
import io.cobalt.tv.ui.ProfilesScreen
import io.cobalt.tv.ui.SettingsScreen
import io.cobalt.tv.ui.SaveDialogs
import io.cobalt.tv.ui.TransfersScreen
import io.cobalt.tv.ui.components.DevFlash
import io.cobalt.tv.ui.components.DevFlashState
import io.cobalt.tv.ui.components.LocalDevFlash
import io.cobalt.tv.ui.components.NumberEntry
import io.cobalt.tv.ui.components.Toast
import io.cobalt.tv.ui.theme.CobaltTheme
import io.cobalt.tv.ui.theme.Cobalt
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val vm: AppViewModel by viewModels()

    /** A TV, driven by the remote, or a phone or tablet, driven by touch. */
    internal val formFactor: FormFactor by lazy { FormFactor.of(this) }

    /** Google Cast, once it has started; null on a TV, or a phone without Play services. */
    private var cast: CastManager? by mutableStateOf(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A TV is landscape; a phone turns as it is held, until something plays.
        requestedOrientation = if (formFactor == FormFactor.TV) {
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_FULL_USER
        }
        // Cast, on a phone or tablet with Google Play services: never on a TV.
        if (formFactor == FormFactor.TOUCH) {
            CastManager.start(this, ContextCompat.getMainExecutor(this)) { manager ->
                cast = manager
                // First, whether it may at all: a cast device fetches for itself, and would go round the VPS.
                manager.allow(!vm.vps.value.on)
                lifecycleScope.launch { vm.vps.collect { manager.allow(!it.on) } }
                lifecycleScope.launch { snapshotFlow { vm.player }.collect(manager::follow) }
            }
        }

        setContent {
            CobaltTheme {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val layout = Layout.of(formFactor, maxWidth, maxHeight)
                    CompositionLocalProvider(LocalLayout provides layout, LocalCast provides cast) {
                        AppRoot(vm)
                        // Floating, where there is something to play; over a
                        // full-screen player, out of the way of its controls.
                        val screen = vm.screen
                        if (screen.offersCast) {
                            // On a phone, clear of the navigation bar and of
                            // the strip above it that says what is playing.
                            val playing = vm.player.state.collectAsState().value.channelOrNull() != null
                            val lift = when {
                                screen.isFullScreen || !layout.compact -> 0.dp
                                playing -> 142.dp
                                else -> 70.dp
                            }
                            CastButton(
                                Modifier
                                    .align(if (screen.isFullScreen) Alignment.TopEnd else Alignment.BottomEnd)
                                    .padding(16.dp)
                                    .padding(bottom = lift),
                            )
                        }
                    }
                }
            }
        }

        // On a phone, a channel or film playing full screen takes the whole
        // screen, sideways, with the system bars out of the way.
        if (formFactor == FormFactor.TOUCH) {
            lifecycleScope.launch {
                snapshotFlow { vm.screen.isFullScreen }.collect(::fullScreen)
            }
        }

        // The first time something is saved, ask to show how it is going: a
        // newer Android shows no notification unasked. Saving goes on either way.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val ask = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
            lifecycleScope.launch {
                vm.transfers.first { jobs -> jobs.any { it.active } }
                val granted = ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
                if (!granted) runCatching { ask.launch(Manifest.permission.POST_NOTIFICATIONS) }
            }
        }

        // The portal's keepalive runs only while the app is on screen.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { vm.keepAlive() }
        }
    }

    private fun fullScreen(on: Boolean) {
        requestedOrientation = if (on) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_FULL_USER
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        if (on) {
            bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            bars.hide(WindowInsetsCompat.Type.systemBars())
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            bars.show(WindowInsetsCompat.Type.systemBars())
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    override fun onStart() {
        super.onStart()
        vm.onForeground()
    }

    override fun onStop() {
        vm.onBackground()
        super.onStop()
    }

    /**
     * The remote's keys, when nothing on screen took them ([RemoteAction] says
     * which key means what). Watching or browsing live TV: digits tune, the
     * channel keys and ◀◀ ▶▶ step through channels, ▶❚❚ returns to the last
     * channel. Anywhere outside the editor: ≡ Menu opens the categories of the
     * list on show (Settings where there are none), Guide opens the full
     * guide, Live goes to the channel list. The film player and the editor
     * handle their own keys.
     */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val action = RemoteAction.of(keyCode) ?: return super.onKeyDown(keyCode, event)
        val screen = vm.screen
        val watching = screen == Screen.Browse || screen == Screen.Player
        val handled = when {
            screen is Screen.Editor || screen is Screen.MediaPlayer -> false
            watching -> when (action) {
                RemoteAction.DIGIT -> RemoteAction.digitOf(keyCode)?.let { vm.digit(it); true } ?: false
                RemoteAction.CHANNEL_UP, RemoteAction.FAST_FORWARD -> { vm.zap(+1); true }
                RemoteAction.CHANNEL_DOWN, RemoteAction.REWIND -> { vm.zap(-1); true }
                RemoteAction.LAST_CHANNEL, RemoteAction.PLAY_PAUSE -> { vm.recall(); true }
                RemoteAction.MENU -> { vm.menu(); true }
                RemoteAction.GUIDE -> { vm.openGuide(); true }
                RemoteAction.LIVE -> { if (screen == Screen.Player) vm.backToBrowse(); true }
                else -> false
            }
            else -> when (action) {
                RemoteAction.MENU -> { vm.menu(); true }
                RemoteAction.GUIDE -> { if (vm.session != null && screen != Screen.Guide) vm.openGuide(); true }
                RemoteAction.LIVE -> {
                    when (screen) {
                        is Screen.Library -> vm.closeLibrary()
                        Screen.Guide -> vm.closeGuide()
                        Screen.Search -> vm.closeSearch()
                        else -> Unit
                    }
                    true
                }
                else -> false
            }
        }
        return handled || super.onKeyDown(keyCode, event)
    }
}

@Composable
private fun AppRoot(vm: AppViewModel) {
    val profiles by vm.profiles.collectAsState()
    val devFlash = remember { DevFlashState() }
    CompositionLocalProvider(LocalDevFlash provides devFlash) {
    Box(Modifier.fillMaxSize().background(Cobalt.Bg)) {
        when (val screen = vm.screen) {
            Screen.Profiles -> profiles?.let { ProfilesScreen(vm, it) }
            is Screen.Editor -> EditorScreen(vm, screen.profileId)
            is Screen.Connecting -> ConnectingScreen(vm, screen.profile)
            is Screen.LoginFailed -> LoginFailedScreen(vm, screen.profile, screen.error)
            Screen.Browse -> vm.session?.let { BrowseScreen(vm, it) }
            Screen.Player -> vm.session?.let { PlayerScreen(vm, it) }
            is Screen.Settings -> SettingsScreen(vm, screen)
            is Screen.Diagnostics -> DiagnosticsScreen(vm, screen)
            is Screen.Library -> LibraryScreen(vm, screen)
            is Screen.MediaPlayer -> MediaPlayerScreen(vm, screen)
            Screen.Guide -> vm.guide?.let { GuideScreen(vm, it) }
            Screen.Search -> vm.search?.let { SearchScreen(vm, it) }
            is Screen.Transfers -> TransfersScreen(vm, screen)
            is Screen.Vps -> VpsScreen(vm, screen)
            is Screen.Control -> vm.control?.let { ControlScreen(vm, it, screen) }
        }
        SaveDialogs(vm)
        CategorySheets(vm)
        NumberEntry(vm.numberTyped)
        Toast(vm.toast)
        DevFlash(devFlash)
    }
    }
}
