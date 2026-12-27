package io.cobalt.tv.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import io.cobalt.tv.AppViewModel
import io.cobalt.tv.CategoryList
import io.cobalt.tv.ShareTest
import io.cobalt.tv.ControlText
import io.cobalt.tv.VpsText
import io.cobalt.tv.save.LocalPlace
import io.cobalt.tv.save.SaveKind
import io.cobalt.tv.save.SaveTo
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import io.cobalt.tv.ui.components.TvTextField
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.text.input.KeyboardType
import io.cobalt.tv.BuildConfig
import io.cobalt.tv.ui.components.AboutBadge
import io.cobalt.tv.ui.components.AdaptiveColumns
import io.cobalt.tv.ui.theme.LocalLayout
import io.cobalt.tv.ui.components.Maker
import io.cobalt.tv.Screen
import io.cobalt.tv.ui.components.Brand
import io.cobalt.tv.ui.components.ButtonStyle
import io.cobalt.tv.ui.components.CobaltButton
import io.cobalt.tv.ui.components.CobaltTab
import io.cobalt.tv.ui.theme.Cobalt
import io.cobalt.tv.ui.theme.screenPadding

/** The app's own settings, and what this box is telling the portal. */
@Composable
fun SettingsScreen(vm: AppViewModel, here: Screen.Settings) {
    val back = remember { FocusRequester() }
    val session = vm.session
    val touch = LocalLayout.current.touch
    BackHandler { vm.closeSettings(here) }

    // Two columns, each scrolling on its own as focus moves down it.
    Column(Modifier.fillMaxSize().background(Cobalt.Bg).padding(Cobalt.screenPadding)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Brand()
            Spacer(Modifier.weight(1f))
            CobaltButton("Back", onClick = { vm.closeSettings(here) }, style = ButtonStyle.Primary, modifier = Modifier.focusRequester(back))
        }
        Text("Settings", style = Cobalt.H1, modifier = Modifier.padding(top = 14.dp))
        AdaptiveColumns(
            first = {
                SaveToSection(vm)
                Section("VPS proxy")
                val vps by vm.vps.collectAsState()
                val line = VpsText.summary(vps)
                Text(
                    line.ifEmpty {
                        "Send everything Cobalt TV fetches from your portals through a server of your own, so that neither your " +
                            "internet provider sees it nor your portal sees your home."
                    },
                    style = Cobalt.Lede,
                )
                CobaltButton(if (line.isEmpty()) "Set up VPS proxy" else "VPS proxy", onClick = vm::openVps, modifier = Modifier.padding(top = 10.dp))
                if (vps.ready) {
                    // Who is the primary of the clients that go by it, and what is narrowed here.
                    ControlText.standingLine(vps.control).takeIf { it.isNotEmpty() }?.let { Text(it, style = Cobalt.Lede, modifier = Modifier.padding(top = 10.dp)) }
                    CobaltButton("Clients and restrictions", onClick = vm::openControl, modifier = Modifier.padding(top = 10.dp))
                }
                Section("Video decoding")
                Text(
                    "This device's hardware decoders play almost everything. If a channel stutters or shows green " +
                        "blocks, software decoding may play it, at more work for the device.",
                    style = Cobalt.Lede,
                )
                Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CobaltTab("Hardware", selected = !vm.forceSoftwareDecoder, onClick = { vm.useSoftwareDecoder(false) })
                    CobaltTab("Software", selected = vm.forceSoftwareDecoder, onClick = { vm.useSoftwareDecoder(true) })
                }
                if (session != null) {
                    Section("Categories")
                    Text(
                        "Pin the categories you use to the top of their list, and hide the ones you never open. " +
                            (if (touch) "Holding a category pins it too." else "Holding OK on a category pins it too."),
                        style = Cobalt.Lede,
                    )
                    Text("The library's categories are set out from each of its sections.", style = Cobalt.Small, modifier = Modifier.padding(top = 4.dp))
                    CobaltButton("Live TV categories", onClick = { vm.editCategories(CategoryList.Live) }, modifier = Modifier.padding(top = 10.dp))
                    Section("Channel list")
                    Text("Kept on this device and fetched again every 12 hours, or now:", style = Cobalt.Lede)
                    Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CobaltButton("Fetch now", onClick = vm::refreshChannels)
                        CobaltButton("Forget and fetch again", onClick = vm::clearChannelCache, style = ButtonStyle.Ghost)
                    }
                }
                Section("Diagnostics")
                Text("Every request to the portal and its answer, to see why something fails.", style = Cobalt.Lede)
                CobaltButton("Show diagnostics", onClick = vm::openDiagnostics, modifier = Modifier.padding(top = 10.dp))
            },
            second = {
                if (session != null) {
                    Section("Portal")
                    Text("Watching ${session.profile.name}. Back on Live TV leaves it too.", style = Cobalt.Lede)
                    CobaltButton("Switch portal", onClick = vm::showProfiles, modifier = Modifier.padding(top = 10.dp), style = ButtonStyle.Ghost)
                    Section("This box")
                    Facts(
                        listOf(
                            "Portal" to session.profile.name,
                            "Endpoint" to session.endpoint,
                            "MAC address" to session.profile.mac,
                            "Model" to session.profile.model,
                            "Connection" to if (session.cleartext) "http, unencrypted" else "https",
                        ),
                    )
                    Section("Account")
                    val account = vm.account
                    when {
                        account == null -> Text("Asking the portal…", style = Cobalt.Small)
                        account.isEmpty() -> Text("The portal gives no account details.", style = Cobalt.Small)
                        else -> Facts(account.take(6))
                    }
                }
                Section("About")
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                    AboutBadge(size = 88.dp)
                    Facts(
                        listOf(
                            "App" to "Cobalt TV ${BuildConfig.VERSION_NAME}",
                            "Player" to "Media3, FFmpeg audio",
                            "Built by" to Maker.LINE,
                        ),
                    )
                }
                Text(
                    "Use only with an IPTV provider you subscribe to. Nothing leaves this device except to the portals, the share and the VPS you set up.",
                    style = Cobalt.Small,
                    modifier = Modifier.padding(top = 10.dp),
                )
            },
        )
    }
    LaunchedEffect(Unit) { if (!touch) runCatching { back.requestFocus() } }
    LaunchedEffect(session) { if (session != null && vm.account == null) vm.loadAccount() }
}

/**
 * Where films and recordings are saved: a share on the network (its address
 * and the password that opens it) or a folder on this device. Whichever is
 * chosen is tried out as it is kept: a small file is written there, and
 * removed.
 */
@Composable
private fun SaveToSection(vm: AppViewModel) {
    val saved by vm.saveTo.collectAsState()
    var kind by remember(saved.kind) { mutableStateOf(saved.kind) }
    Section("Where to save")
    Text(
        "Films, series and recordings go to a share on your network (SAND Harbor, a NAS, any WebDAV server) or to this device.",
        style = Cobalt.Lede,
    )
    Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        CobaltTab("A share on the network", selected = kind == SaveKind.SHARE, onClick = { kind = SaveKind.SHARE })
        CobaltTab("This device", selected = kind == SaveKind.FOLDER, onClick = { kind = SaveKind.FOLDER })
    }
    when (kind) {
        SaveKind.SHARE -> SaveToShare(vm, saved)
        SaveKind.FOLDER -> SaveToDevice(vm, saved)
    }
    when (val test = vm.shareTest) {
        ShareTest.Idle -> Unit
        ShareTest.Testing -> Text("Trying it…", style = Cobalt.Small, modifier = Modifier.padding(top = 8.dp))
        is ShareTest.Ok -> Text(test.line, style = Cobalt.Small.copy(color = Cobalt.AccentBright), modifier = Modifier.padding(top = 8.dp))
        is ShareTest.Failed -> Text(test.message, style = Cobalt.Small.copy(color = Cobalt.Warn), modifier = Modifier.padding(top = 8.dp))
    }
}

@Composable
private fun SaveToShare(vm: AppViewModel, saved: SaveTo) {
    var url by remember(saved.url) { mutableStateOf(saved.url) }
    var password by remember(saved.password) { mutableStateOf(saved.password) }
    var user by remember(saved.user) { mutableStateOf(saved.user) }
    TvTextField(
        label = "Share address",
        value = url,
        onValueChange = { url = it },
        placeholder = "http://192.168.1.20:8123/dav/",
        keyboardType = KeyboardType.Uri,
        monospace = true,
        modifier = Modifier.padding(top = 10.dp),
    )
    TvTextField(
        label = "User",
        value = user,
        onValueChange = { user = it },
        note = "A NAS's WebDAV user. SAND has none: leave it empty.",
        modifier = Modifier.padding(top = 8.dp),
    )
    TvTextField(
        label = "Password",
        value = password,
        onValueChange = { password = it },
        secret = true,
        note = "On SAND, the vault's password, or a sub vault's for /sub/<name>/. On a NAS, the WebDAV user's.",
        modifier = Modifier.padding(top = 8.dp),
    )
    Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        CobaltButton("Save and test", onClick = { vm.setSaveTo(url, password, user) })
        CobaltButton("Downloads", onClick = vm::openTransfers, style = ButtonStyle.Ghost)
    }
}

/** The folders on this device there are to save to. Choosing one keeps it, having asked Android where it must be asked. */
@Composable
private fun SaveToDevice(vm: AppViewModel, saved: SaveTo) {
    val context = LocalContext.current
    val places = remember { vm.localPlaces() }
    var asked by remember { mutableStateOf<LocalPlace?>(null) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val place = asked
        asked = null
        if (granted && place != null) vm.setSaveFolder(place.dir.path) else vm.saveFolderRefused()
    }
    val choose = { place: LocalPlace ->
        val allowed = !place.needsPermission ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        if (allowed) {
            vm.setSaveFolder(place.dir.path)
        } else {
            asked = place
            ask.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }
    if (places.isEmpty()) {
        Text("This device has no storage an app can save to.", style = Cobalt.Small, modifier = Modifier.padding(top = 10.dp))
    }
    places.forEach { place ->
        val current = saved.kind == SaveKind.FOLDER && saved.dir == place.dir.path
        Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CobaltButton(place.title, onClick = { choose(place) }, style = if (current) ButtonStyle.Primary else ButtonStyle.Normal)
            if (current) Text("Saving here", style = Cobalt.Small.copy(color = Cobalt.AccentBright))
        }
        Text(place.dir.path, fontFamily = FontFamily.Monospace, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
        Text(place.note, style = Cobalt.Small, modifier = Modifier.padding(top = 2.dp))
    }
    CobaltButton("Downloads", onClick = vm::openTransfers, style = ButtonStyle.Ghost, modifier = Modifier.padding(top = 10.dp))
}

@Composable
private fun Section(title: String) {
    Text(title, style = Cobalt.H2, modifier = Modifier.padding(top = 20.dp, bottom = 6.dp))
}

/** `.about-lines`: muted names, monospace values. */
@Composable
private fun Facts(rows: List<Pair<String, String>>) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        rows.forEach { (name, value) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(name, style = Cobalt.Small.copy(fontSize = 15.sp), modifier = Modifier.width(120.dp))
                Text(value, fontFamily = FontFamily.Monospace, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
