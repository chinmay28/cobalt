package io.cobalt.tv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import io.cobalt.profiles.Field
import io.cobalt.profiles.Profile
import io.cobalt.profiles.ProfileDraft
import io.cobalt.stalker.PortalUrl
import io.cobalt.tv.AppViewModel
import io.cobalt.tv.MacEntry
import io.cobalt.tv.Messages
import io.cobalt.tv.ui.components.Brand
import io.cobalt.tv.ui.components.ButtonStyle
import io.cobalt.tv.ui.components.CenterScreen
import io.cobalt.tv.ui.components.Lede
import io.cobalt.tv.ui.components.MacBoxes
import io.cobalt.tv.ui.components.CobaltButton
import io.cobalt.tv.ui.components.CobaltSurface
import io.cobalt.tv.ui.components.TvTextField
import io.cobalt.tv.ui.theme.Cobalt
import io.cobalt.tv.ui.theme.LocalLayout
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import io.cobalt.tv.ui.theme.screenPadding

private val MODELS = listOf("MAG250", "MAG254", "MAG322", "MAG420", "MAG520")

/**
 * The profile editor: name, portal address and MAC up front, the rarer
 * identity fields under "More". Problems are marked on their fields once the
 * user tries to save.
 */
@Composable
fun EditorScreen(vm: AppViewModel, profileId: String?) {
    var loaded by remember { mutableStateOf(profileId == null) }
    var existing by remember { mutableStateOf<Profile?>(null) }
    var draft by remember { mutableStateOf(ProfileDraft()) }
    var tried by remember { mutableStateOf(false) }
    var keypad by remember { mutableStateOf(false) }
    var more by remember { mutableStateOf(false) }
    var fromKeypad by remember { mutableStateOf(false) }
    val nameField = remember { FocusRequester() }
    val macField = remember { FocusRequester() }

    LaunchedEffect(profileId) {
        if (profileId != null) {
            existing = vm.profile(profileId)
            existing?.let { draft = it.toDraft(); more = it.serial != null || it.deviceId != null || it.signature != null }
            loaded = true
        }
    }
    if (!loaded) return

    if (keypad) {
        MacKeypad(
            initial = draft.mac,
            onDone = { draft = draft.copy(mac = it); keypad = false; fromKeypad = true },
            onCancel = { keypad = false; fromKeypad = true },
        )
        return
    }
    val layout = LocalLayout.current
    LaunchedEffect(keypad) {
        // A finger needs no focus to start from, except back on the MAC it just entered.
        if (!layout.touch || fromKeypad) runCatching { (if (fromKeypad) macField else nameField).requestFocus() }
    }

    BackHandler { vm.showProfiles() }
    val errors = if (tried) draft.errors() else emptyMap()
    fun err(f: Field) = errors[f]?.let(Messages::field)
    val base = PortalUrl.normalize(draft.portalUrl)

    val intro: @Composable ColumnScope.() -> Unit = {
        Text(if (existing == null) "Add a portal" else "Edit portal", style = Cobalt.H1)
        Text(
            "Your provider gives you a portal address and registers a MAC address for your box. " +
                "Cobalt TV logs in as that box.",
            style = Cobalt.Lede,
            modifier = Modifier.padding(top = 8.dp),
        )
        if (base != null && PortalUrl.isCleartext(base)) {
            Text(
                "This portal uses plain http: what you watch, and the MAC address, cross the network unencrypted.",
                style = Cobalt.Small.copy(color = Cobalt.Warn),
                modifier = Modifier.padding(top = 14.dp),
            )
        }
    }
    val actions: @Composable () -> Unit = {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CobaltButton(
                if (existing == null) "Save and open" else "Save",
                style = ButtonStyle.Primary,
                onClick = {
                    tried = true
                    if (draft.validate() is ProfileDraft.Result.Valid) vm.saveProfile(profileId, draft)
                },
            )
            CobaltButton("Cancel", onClick = vm::showProfiles, style = ButtonStyle.Ghost)
        }
    }
    val fields: @Composable ColumnScope.() -> Unit = {
        TvTextField(
            "Name", draft.name, { draft = draft.copy(name = it) },
            placeholder = "Living room", error = err(Field.NAME), outerRequester = nameField,
        )
        TvTextField(
            "Portal address", draft.portalUrl, { draft = draft.copy(portalUrl = it) },
            placeholder = "http://portal.example.com/c/", error = err(Field.PORTAL_URL),
            keyboardType = KeyboardType.Uri,
            note = base?.let { "Will look for the portal at $it" },
        )
        Column {
            Text("MAC address", style = Cobalt.Small, modifier = Modifier.padding(start = 2.dp, bottom = 4.dp))
            CobaltSurface(
                onClick = { keypad = true },
                modifier = Modifier.fillMaxWidth().focusRequester(macField),
                container = Cobalt.Surface,
                border = if (err(Field.MAC) != null) Cobalt.Error else Cobalt.Border,
                focusedScale = 1.02f,
            ) {
                Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(draft.mac.ifEmpty { "—" }, style = Cobalt.Mono.copy(fontSize = 18.sp), modifier = Modifier.weight(1f))
                    Text(if (layout.touch) "Tap to enter" else "OK to enter", style = Cobalt.Small)
                }
            }
            err(Field.MAC)?.let { Text(it, color = Cobalt.Error, fontSize = 13.sp, modifier = Modifier.padding(start = 2.dp, top = 3.dp)) }
        }
        Column {
            Text("Box model", style = Cobalt.Small, modifier = Modifier.padding(start = 2.dp, bottom = 6.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MODELS.forEach { model ->
                    io.cobalt.tv.ui.components.CobaltTab(model, selected = draft.model == model, onClick = { draft = draft.copy(model = model) })
                }
            }
        }
        if (!more) {
            CobaltButton("More: serial number, device ID, signature", onClick = { more = true }, style = ButtonStyle.Ghost)
        } else {
            Text("Only if your provider asks for them.", style = Cobalt.Small)
            TvTextField("Serial number", draft.serial, { draft = draft.copy(serial = it) }, error = err(Field.SERIAL), monospace = true)
            TvTextField("Device ID", draft.deviceId, { draft = draft.copy(deviceId = it) }, error = err(Field.DEVICE_ID), monospace = true)
            TvTextField(
                "Device ID 2", draft.deviceId2, { draft = draft.copy(deviceId2 = it) },
                error = err(Field.DEVICE_ID2), monospace = true, note = "Left empty, Device ID is sent again",
            )
            TvTextField("Signature", draft.signature, { draft = draft.copy(signature = it) }, error = err(Field.SIGNATURE), monospace = true)
            TvTextField(
                "Other model", draft.model, { draft = draft.copy(model = it) },
                error = err(Field.MODEL), note = "Sent as the box's model",
            )
        }
    }

    if (layout.compact) {
        // A phone: everything in one column, the buttons at the end.
        Column(
            Modifier.fillMaxSize().background(Cobalt.Bg).padding(Cobalt.screenPadding).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Brand()
            intro()
            fields()
            actions()
            Spacer(Modifier.height(24.dp))
        }
        return
    }

    Row(Modifier.fillMaxSize().background(Cobalt.Bg).padding(Cobalt.screenPadding), horizontalArrangement = Arrangement.spacedBy(40.dp)) {
        Column(Modifier.width(300.dp)) {
            Brand()
            Spacer(Modifier.height(28.dp))
            intro()
            Spacer(Modifier.weight(1f))
            actions()
        }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 4.dp, horizontal = 6.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            fields()
            Spacer(Modifier.height(24.dp))
        }
    }
}

/**
 * The MAC, keyed in on a hex keypad, as SAND TV keys in its pairing code:
 * the address in code boxes on top, the keys beneath. The remote's number
 * keys type too.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MacKeypad(initial: String, onDone: (String) -> Unit, onCancel: () -> Unit) {
    var digits by remember { mutableStateOf(MacEntry.digitsOf(initial)) }
    val firstKey = remember { FocusRequester() }
    val done = remember { FocusRequester() }
    BackHandler(onBack = onCancel)

    CenterScreen(
        Modifier.onPreviewKeyEvent { e ->
            if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            val d = e.key.nativeKeyCode - android.view.KeyEvent.KEYCODE_0
            when {
                d in 0..9 -> { digits = MacEntry.append(digits, '0' + d); true }
                e.key == Key.Backspace || e.key == Key.Delete -> { digits = digits.dropLast(1); true }
                else -> false
            }
        },
    ) {
        Brand(Modifier.padding(bottom = 14.dp))
        Text("Enter the MAC address", style = Cobalt.H1)
        Lede("Twelve characters, exactly as your provider registered them. Most begin 00:1A:79.")
        val compact = LocalLayout.current.compact
        MacBoxes(MacEntry.boxes(digits), small = compact)
        Spacer(Modifier.height(22.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // Eight keys a row for a remote to cross; four, and bigger, for a thumb.
            MacEntry.KEYS.chunked(if (compact) 4 else 8).forEachIndexed { row, keys ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    keys.forEachIndexed { i, k ->
                        CobaltSurface(
                            onClick = {
                                digits = MacEntry.append(digits, k)
                                if (digits.length == MacEntry.LENGTH) runCatching { done.requestFocus() }
                            },
                            modifier = Modifier.size(if (compact) 64.dp else 50.dp, if (compact) 48.dp else 40.dp).then(if (row == 0 && i == 0) Modifier.focusRequester(firstKey) else Modifier),
                            focusedScale = 1.1f,
                        ) {
                            Text(
                                k.toString(),
                                fontSize = 20.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.align(Alignment.Center),
                            )
                        }
                    }
                }
            }
        }
        FlowRow(
            Modifier.padding(top = 18.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            CobaltButton("⌫ Delete", onClick = { digits = digits.dropLast(1) })
            CobaltButton("Start with 00:1A:79", onClick = { digits = MacEntry.withPrefix(digits) }, style = ButtonStyle.Ghost)
            CobaltButton("Clear", onClick = { digits = "" }, style = ButtonStyle.Ghost)
            CobaltButton(
                "Done",
                onClick = { onDone(MacEntry.format(digits)) },
                style = ButtonStyle.Primary,
                enabled = digits.length == MacEntry.LENGTH,
                modifier = Modifier.focusRequester(done),
            )
        }
    }
    val touch = LocalLayout.current.touch
    LaunchedEffect(Unit) { if (!touch) runCatching { firstKey.requestFocus() } }
}
