package io.ipstb.tv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import io.ipstb.profiles.Profile
import io.ipstb.stalker.PortalError
import io.ipstb.stalker.PortalUrl
import io.ipstb.tv.AppViewModel
import io.ipstb.tv.MacEntry
import io.ipstb.tv.Messages
import io.ipstb.tv.ui.components.ButtonStyle
import io.ipstb.tv.ui.components.CenterScreen
import io.ipstb.tv.ui.components.Lede
import io.ipstb.tv.ui.components.Logo
import io.ipstb.tv.ui.components.MacBoxes
import io.ipstb.tv.ui.components.SandButton
import io.ipstb.tv.ui.theme.Sand

/** SAND TV's loading screen: the logo, and what is happening. */
@Composable
fun ConnectingScreen(vm: AppViewModel, profile: Profile) {
    val cancel = remember { FocusRequester() }
    BackHandler { vm.showProfiles() }
    CenterScreen {
        Logo()
        Text("Connecting to ${profile.name}…", style = Sand.H2, modifier = Modifier.padding(top = 24.dp))
        Text(
            PortalUrl.normalize(profile.portalUrl)?.substringAfter("://") ?: profile.portalUrl,
            style = Sand.Lede,
            modifier = Modifier.padding(top = 6.dp, bottom = 22.dp),
        )
        SandButton("Cancel", onClick = vm::showProfiles, style = ButtonStyle.Ghost, modifier = Modifier.focusRequester(cancel))
    }
    LaunchedEffect(Unit) { runCatching { cancel.requestFocus() } }
}

/**
 * Why the login failed, in words. A MAC the portal does not know is the
 * usual first-day problem, so that one shows the MAC being sent, in the code
 * boxes, to read off to the provider.
 */
@Composable
fun LoginFailedScreen(vm: AppViewModel, profile: Profile, error: PortalError) {
    val retry = remember { FocusRequester() }
    val host = PortalUrl.normalize(profile.portalUrl)?.substringAfter("://")
    val message = Messages.portal(error, host)
    BackHandler { vm.showProfiles() }
    CenterScreen {
        Logo(64.dp)
        Text(message.title, style = Sand.H1, modifier = Modifier.padding(top = 20.dp, bottom = 8.dp))
        Lede(message.body)
        if (error == PortalError.MacNotRegistered || error == PortalError.AccountExpired || error is PortalError.DeviceMismatch) {
            MacBoxes(MacEntry.boxes(MacEntry.digitsOf(profile.mac)), small = true)
            Text("Sent as a ${profile.model}", style = Sand.Small, modifier = Modifier.padding(top = 8.dp, bottom = 10.dp))
        }
        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            SandButton("Try again", onClick = { vm.connect(profile) }, style = ButtonStyle.Primary, modifier = Modifier.focusRequester(retry))
            SandButton("Edit this portal", onClick = { vm.editProfile(profile) })
            SandButton("Other portals", onClick = vm::showProfiles, style = ButtonStyle.Ghost)
            SandButton("Details", onClick = vm::openDiagnostics, style = ButtonStyle.Ghost)
        }
    }
    LaunchedEffect(Unit) { runCatching { retry.requestFocus() } }
}
