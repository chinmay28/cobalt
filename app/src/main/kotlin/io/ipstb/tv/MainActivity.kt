package io.ipstb.tv

import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.ipstb.tv.ui.BrowseScreen
import io.ipstb.tv.ui.ConnectingScreen
import io.ipstb.tv.ui.DiagnosticsScreen
import io.ipstb.tv.ui.EditorScreen
import io.ipstb.tv.ui.LoginFailedScreen
import io.ipstb.tv.ui.PlayerScreen
import io.ipstb.tv.ui.ProfilesScreen
import io.ipstb.tv.ui.SettingsScreen
import io.ipstb.tv.ui.components.NumberEntry
import io.ipstb.tv.ui.components.Toast
import io.ipstb.tv.ui.theme.IpstbTheme
import io.ipstb.tv.ui.theme.Sand
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val vm: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { IpstbTheme { AppRoot(vm) } }

        // The portal's keepalive runs only while the app is on screen.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { vm.keepAlive() }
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
     * The remote's own keys, when nothing on screen took them: number keys
     * tune, and the channel and last-channel keys do what they say. Only while
     * watching or browsing, so typing in the editor is left alone.
     */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val watching = vm.screen == Screen.Browse || vm.screen == Screen.Player
        if (watching) {
            when (keyCode) {
                in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> {
                    vm.digit(keyCode - KeyEvent.KEYCODE_0)
                    return true
                }
                in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> {
                    vm.digit(keyCode - KeyEvent.KEYCODE_NUMPAD_0)
                    return true
                }
                KeyEvent.KEYCODE_LAST_CHANNEL, KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                    vm.recall()
                    return true
                }
                KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_MEDIA_NEXT -> {
                    vm.zap(+1)
                    return true
                }
                KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                    vm.zap(-1)
                    return true
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }
}

@Composable
private fun AppRoot(vm: AppViewModel) {
    val profiles by vm.profiles.collectAsState()
    Box(Modifier.fillMaxSize().background(Sand.Bg)) {
        when (val screen = vm.screen) {
            Screen.Profiles -> profiles?.let { ProfilesScreen(vm, it) }
            is Screen.Editor -> EditorScreen(vm, screen.profileId)
            is Screen.Connecting -> ConnectingScreen(vm, screen.profile)
            is Screen.LoginFailed -> LoginFailedScreen(vm, screen.profile, screen.error)
            Screen.Browse -> vm.session?.let { BrowseScreen(vm, it) }
            Screen.Player -> vm.session?.let { PlayerScreen(vm, it) }
            is Screen.Settings -> SettingsScreen(vm, screen)
            is Screen.Diagnostics -> DiagnosticsScreen(vm, screen)
        }
        NumberEntry(vm.numberTyped)
        Toast(vm.toast)
    }
}
