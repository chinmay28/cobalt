package io.cobalt.tv.ui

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
import io.cobalt.tv.ui.theme.LocalLayout
import io.cobalt.profiles.Profile
import io.cobalt.stalker.PortalError
import io.cobalt.stalker.PortalUrl
import io.cobalt.tv.AppViewModel
import io.cobalt.tv.MacEntry
import io.cobalt.tv.Messages
import io.cobalt.tv.ui.components.ButtonStyle
import io.cobalt.tv.ui.components.CenterScreen
import io.cobalt.tv.ui.components.Lede
import io.cobalt.tv.ui.components.Logo
import io.cobalt.tv.ui.components.MacBoxes
import io.cobalt.tv.ui.components.CobaltButton
import io.cobalt.tv.ui.theme.Cobalt

/** SAND TV's loading screen: the logo, and what is happening. */
@Composable
fun ConnectingScreen(vm: AppViewModel, profile: Profile) {
    val cancel = remember { FocusRequester() }
    BackHandler { vm.showProfiles() }
    CenterScreen {
        Logo()
        Text("Connecting to ${profile.name}…", style = Cobalt.H2, modifier = Modifier.padding(top = 24.dp))
        Text(
            PortalUrl.normalize(profile.portalUrl)?.substringAfter("://") ?: profile.portalUrl,
            style = Cobalt.Lede,
            modifier = Modifier.padding(top = 6.dp, bottom = 22.dp),
        )
        CobaltButton("Cancel", onClick = vm::showProfiles, style = ButtonStyle.Ghost, modifier = Modifier.focusRequester(cancel))
    }
    val touch = LocalLayout.current.touch
    LaunchedEffect(Unit) { if (!touch) runCatching { cancel.requestFocus() } }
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
        Text(message.title, style = Cobalt.H1, modifier = Modifier.padding(top = 20.dp, bottom = 8.dp))
        Lede(message.body)
        if (error == PortalError.MacNotRegistered || error == PortalError.AccountExpired || error is PortalError.DeviceMismatch) {
            MacBoxes(MacEntry.boxes(MacEntry.digitsOf(profile.mac)), small = true)
            Text("Sent as a ${profile.model}", style = Cobalt.Small, modifier = Modifier.padding(top = 8.dp, bottom = 10.dp))
        }
        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            CobaltButton("Try again", onClick = { vm.connect(profile) }, style = ButtonStyle.Primary, modifier = Modifier.focusRequester(retry))
            CobaltButton("Edit this portal", onClick = { vm.editProfile(profile) })
            CobaltButton("Other portals", onClick = vm::showProfiles, style = ButtonStyle.Ghost)
            CobaltButton("Details", onClick = vm::openDiagnostics, style = ButtonStyle.Ghost)
        }
    }
    val touch = LocalLayout.current.touch
    LaunchedEffect(Unit) { if (!touch) runCatching { retry.requestFocus() } }
}
