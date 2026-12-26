package io.cobalt.tv.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import io.cobalt.tv.AppViewModel
import io.cobalt.tv.Screen
import io.cobalt.tv.VpsStage
import io.cobalt.tv.VpsText
import io.cobalt.tv.ui.components.AdaptiveColumns
import io.cobalt.tv.ui.components.Brand
import io.cobalt.tv.ui.components.ButtonStyle
import io.cobalt.tv.ui.components.CobaltButton
import io.cobalt.tv.ui.components.TvTextField
import io.cobalt.tv.ui.theme.Cobalt
import io.cobalt.tv.ui.theme.LocalLayout
import io.cobalt.tv.ui.theme.screenPadding
import io.cobalt.vps.Setup
import io.cobalt.vps.Step
import io.cobalt.vps.Target
import io.cobalt.vps.VpsProxy
import io.cobalt.vps.VpsStatus
import java.text.DateFormat
import java.util.Date

/**
 * Going by a VPS: which machine, the key to add to it, the setting up as it
 * goes along, and then how it stands. What a remote or a finger is most
 * likely to want at each stage has the focus when it comes up.
 */
@Composable
fun VpsScreen(vm: AppViewModel, here: Screen.Vps) {
    val status by vm.vps.collectAsState()
    var want by remember { mutableStateOf<VpsStage?>(null) }
    val stage = VpsStage.of(status, want)
    val main = remember { FocusRequester() }
    val touch = LocalLayout.current.touch
    // Backing out of a form goes to what was under it, before it leaves the screen.
    val leave = { if (want != null && (status.setup != null || status.ready)) want = null else vm.closeVps(here) }
    BackHandler(onBack = leave)

    Column(Modifier.fillMaxSize().background(Cobalt.Bg).padding(Cobalt.screenPadding)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Brand()
            Spacer(Modifier.weight(1f))
            CobaltButton("Back", onClick = leave, style = ButtonStyle.Ghost)
        }
        Text("VPS proxy", style = Cobalt.H1, modifier = Modifier.padding(top = 14.dp, bottom = 10.dp))
        when (stage) {
            VpsStage.AIM -> Aim(status, main) { vm.onVps { aim(it) }; want = VpsStage.KEY }
            VpsStage.KEY -> Key(status, main, onStart = { want = null; vm.onVps { setUp() } }, onAim = { want = VpsStage.AIM }, copied = { vm.showToast("Copied") })
            VpsStage.RUNNING -> AdaptiveColumns(
                first = { Steps(status.setup!!) },
                second = {
                    Paragraph("This takes a few minutes, longer on a small VPS. Keep the app open until it is done.")
                    Buttons { CobaltButton("Stop", onClick = { vm.onVps { cancel() } }, modifier = Modifier.focusRequester(main)) }
                },
            )
            VpsStage.ASKING -> Ask(status.setup!!, main, onTrust = { vm.onVps { trust() } }, onStop = { vm.onVps { cancel() } })
            VpsStage.FAILED -> Failed(
                status, main,
                onRetry = { vm.onVps { setUp() } }, onKey = { want = VpsStage.KEY }, onAim = { want = VpsStage.AIM }, onForget = { vm.onVps { forget() } },
            )
            VpsStage.ON, VpsStage.OFF -> Standing(vm, status, main, onAgain = { want = if (status.lost) VpsStage.AIM else VpsStage.KEY })
        }
    }
    LaunchedEffect(stage) {
        // What belongs to the new stage is there from the next frame.
        withFrameNanos { }
        if (!touch) runCatching { main.requestFocus() }
    }
}

@Composable
private fun Paragraph(text: String, warn: Boolean = false) {
    Text(text, style = if (warn) Cobalt.Lede.copy(color = Cobalt.Warn) else Cobalt.Lede, modifier = Modifier.padding(bottom = 10.dp))
}

@Composable
private fun Mono(text: String) {
    Text(
        text,
        style = Cobalt.Mono.copy(fontSize = 14.sp, lineHeight = 19.sp),
        modifier = Modifier.fillMaxWidth().background(Cobalt.Surface, RoundedCornerShape(8.dp)).padding(12.dp),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Buttons(content: @Composable () -> Unit) {
    FlowRow(
        // Below, too: a button in focus grows, and the column it is in clips.
        Modifier.padding(top = 14.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) { content() }
}

@Composable
private fun Aim(status: VpsStatus, main: FocusRequester, onAim: (Target) -> Unit) {
    var host by remember { mutableStateOf(status.target.host) }
    var port by remember { mutableStateOf(status.target.port.toString()) }
    var user by remember { mutableStateOf(status.target.user) }
    var tried by remember { mutableStateOf(false) }
    val target = Target(host.trim().trim('[', ']'), port.trim().ifEmpty { "22" }.toIntOrNull() ?: -1, user.trim().ifEmpty { "root" })
    val wrong = if (tried) VpsProxy.problems(target) else emptyMap()
    AdaptiveColumns(
        first = {
            TvTextField(
                "VPS address", host, { host = it }, placeholder = "203.0.113.7", error = wrong["host"],
                note = "Its IP address or name", keyboardType = KeyboardType.Uri, monospace = true, outerRequester = main,
            )
            TvTextField("SSH port", port, { port = it }, error = wrong["port"], note = "22 unless you changed it", keyboardType = KeyboardType.Number, modifier = Modifier.padding(top = 10.dp))
            TvTextField("User", user, { user = it }, error = wrong["user"], note = "root, or one that can use sudo without a password", modifier = Modifier.padding(top = 10.dp))
            Buttons {
                CobaltButton("Next", style = ButtonStyle.Primary, onClick = { tried = true; if (VpsProxy.problems(target).isEmpty()) onAim(target) })
            }
        },
        second = {
            Paragraph(
                "Everything Cobalt TV fetches from your portals can go by a small server of yours somewhere else, over SSH. Your internet " +
                    "provider then sees one encrypted connection, and your portal sees the VPS's address in place of yours. Any Debian or Ubuntu VPS will do.",
            )
            Paragraph(
                "Between the VPS and your portal it is as it was: plain where the portal is plain. Whoever runs the VPS could see it, and your MAC address.",
            )
            Paragraph("While it is on, casting to a Chromecast is off: it would fetch the video directly, round the VPS.")
        },
    )
}

@Composable
private fun Key(status: VpsStatus, main: FocusRequester, onStart: () -> Unit, onAim: () -> Unit, copied: () -> Unit) {
    if (status.publicKey.isEmpty()) return Paragraph("Making a key…")
    val touch = LocalLayout.current.touch
    val context = LocalContext.current
    fun copy(text: String) {
        (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Cobalt TV's key", text))
        copied()
    }
    val (host, port, user) = status.target
    val text: @Composable ColumnScope.() -> Unit = {
        Paragraph("Add this key to the VPS: on a line of its own in ~/.ssh/authorized_keys of $user on $host${if (port == 22) "" else ", port $port"}.")
        Mono(status.publicKey)
        if (touch) {
            Buttons {
                CobaltButton("Copy the key", onClick = { copy(status.publicKey) }, style = ButtonStyle.Primary)
                CobaltButton("Copy a command that adds it", onClick = { copy(VpsText.addCommand(status.publicKey)) })
            }
        }
        Paragraph("")
        Paragraph(
            "While it is being set up the key can do anything on the VPS. When that is done it is taken out again, and replaced by one that " +
                "can carry connections and do nothing else.",
        )
        Buttons {
            CobaltButton("I've added it", onClick = onStart, style = ButtonStyle.Primary, modifier = Modifier.focusRequester(main))
            CobaltButton("Change the VPS", onClick = onAim, style = ButtonStyle.Ghost)
        }
    }
    val code: @Composable ColumnScope.() -> Unit = {
        Paragraph(if (touch) "Or scan it with another device:" else "Scan it with a phone, and paste it from there:")
        QrCode(status.publicKey, if (touch) 220.dp else 260.dp)
    }
    AdaptiveColumns(first = text, second = code)
}

/** [text] as a QR code: dark on white whatever the theme, with the quiet edge a camera needs. */
@Composable
private fun QrCode(text: String, size: Dp) {
    val bits = remember(text) { QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0) }
    Canvas(Modifier.size(size).clip(RoundedCornerShape(8.dp)).background(Color.White).semantics { contentDescription = "The key as a QR code" }) {
        val cell = this.size.width / bits.width
        for (y in 0 until bits.height) for (x in 0 until bits.width) {
            if (bits[x, y]) drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell + 0.5f, cell + 0.5f))
        }
    }
}

@Composable
private fun Steps(setup: Setup) {
    val failed = setup.phase == Setup.Phase.FAILED
    Row(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
        Text(if (failed) "Stopped" else "Setting up", style = Cobalt.H2, modifier = Modifier.weight(1f))
        Text("${setup.percent}%", style = Cobalt.H2.copy(color = Cobalt.Muted))
    }
    Box(Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp)).background(Cobalt.Border)) {
        Box(Modifier.fillMaxWidth(setup.percent / 100f).fillMaxHeight().background(if (failed) Cobalt.Error else Cobalt.AccentBright))
    }
    Column(Modifier.padding(top = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Step.entries.forEach { step ->
            val done = step < setup.step
            val now = step == setup.step
            Row {
                Text(
                    if (done) "✓" else if (now && failed) "✕" else if (now) "…" else "",
                    color = if (now && failed) Cobalt.Error else Cobalt.AccentBright,
                    modifier = Modifier.width(26.dp),
                )
                Column {
                    Text(step.title, color = if (done || now) Cobalt.Text else Cobalt.Faint, fontSize = 17.sp)
                    if (now && setup.note.isNotEmpty()) Text(setup.note, style = Cobalt.Small, maxLines = 2)
                }
            }
        }
    }
}

@Composable
private fun Ask(setup: Setup, main: FocusRequester, onTrust: () -> Unit, onStop: () -> Unit) {
    AdaptiveColumns(
        first = {
            Text("Is this your VPS?", style = Cobalt.H2, modifier = Modifier.padding(bottom = 6.dp))
            Paragraph("It shows this fingerprint. You are asked only once; from then on nothing else is taken for it.")
            Mono(setup.fingerprint)
            Buttons {
                CobaltButton("Yes, it's mine", onClick = onTrust, style = ButtonStyle.Primary, modifier = Modifier.focusRequester(main))
                CobaltButton("Stop", onClick = onStop)
            }
        },
        second = {
            Paragraph("To be sure, compare it with what this says on the VPS. One of its lines should have it.")
            Mono("for k in /etc/ssh/ssh_host_*_key.pub; do ssh-keygen -lf \$k; done")
        },
    )
}

@Composable
private fun Failed(status: VpsStatus, main: FocusRequester, onRetry: () -> Unit, onKey: () -> Unit, onAim: () -> Unit, onForget: () -> Unit) {
    val setup = status.setup ?: return
    val message = VpsText.problem(setup.problem ?: return, setup.detail)
    AdaptiveColumns(
        first = {
            Text(message.title, style = Cobalt.H2.copy(color = Cobalt.Warn), modifier = Modifier.padding(bottom = 6.dp))
            Paragraph(message.body)
            Buttons {
                CobaltButton("Try again", onClick = onRetry, style = ButtonStyle.Primary, modifier = Modifier.focusRequester(main))
                CobaltButton("Show the key", onClick = onKey)
                if (!status.on) CobaltButton("Change the VPS", onClick = onAim)
                if (!status.on) CobaltButton("Forget the VPS", onClick = onForget, style = ButtonStyle.Ghost)
            }
        },
        second = { Steps(setup) },
    )
}

@Composable
private fun Standing(vm: AppViewModel, status: VpsStatus, main: FocusRequester, onAgain: () -> Unit) {
    // Going straight out again is what all of this is there to prevent: it is asked about first.
    var sure by remember(status.on) { mutableStateOf("") }
    val keepOn = remember { FocusRequester() }
    val touch = LocalLayout.current.touch
    if (sure.isNotEmpty()) {
        val forget = sure == "forget"
        BackHandler { sure = "" }
        Column {
            Text(if (forget) "Forget the VPS?" else "Switch the proxy off?", style = Cobalt.H2.copy(color = Cobalt.Warn))
            Paragraph("It is still on. Once it is off, your portals are reached straight from here, and your internet provider can see it.")
            Buttons {
                CobaltButton(if (forget) "Yes, forget it" else "Yes, switch it off", style = ButtonStyle.Primary, onClick = {
                    sure = ""
                    vm.onVps { if (forget) forget() else switch(false) }
                })
                CobaltButton("Keep it on", onClick = { sure = "" }, modifier = Modifier.focusRequester(keepOn))
            }
        }
        LaunchedEffect(Unit) { if (!touch) runCatching { keepOn.requestFocus() } }
        return
    }
    fun time(millis: Long) = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(millis))
    val up = status.tunnel?.up == true
    AdaptiveColumns(
        first = {
            when {
                status.lost -> {
                    Text("How to reach the VPS can no longer be read", style = Cobalt.H2.copy(color = Cobalt.Warn))
                    Paragraph("This device lost the key it kept it with. Nothing goes anywhere until you set the VPS up again, or forget it.")
                }
                status.on && up -> {
                    Text("Everything goes by the VPS", style = Cobalt.H2.copy(color = Cobalt.AccentBright))
                    Paragraph("Channels, films, pictures and downloads. If the tunnel drops they stop; they never go straight from here by themselves.")
                }
                status.on -> {
                    Text("The tunnel is down", style = Cobalt.H2.copy(color = Cobalt.Warn))
                    Paragraph("Nothing plays until it is back, and nothing goes round it. It is being tried again." + (status.tunnel?.failure?.let { " ($it)" } ?: ""))
                }
                else -> {
                    Text("Switched off", style = Cobalt.H2)
                    Paragraph("Your portals are reached straight from here.")
                }
            }
            if (status.setup?.keyLeft == true) {
                Paragraph(
                    "Take the key off the VPS: it could not be removed from ${status.target.user}'s authorized_keys, so it can still change the VPS. " +
                        "Remove the line that ends in “${status.publicKey.substringAfterLast(' ')}”.",
                    warn = true,
                )
            }
            Buttons {
                if (status.on && !status.lost) {
                    CobaltButton("See where things go", onClick = vm::openDiagnostics, style = ButtonStyle.Primary, modifier = Modifier.focusRequester(main))
                } else if (!status.lost) {
                    CobaltButton("Switch it on", onClick = { vm.onVps { switch(true) } }, style = ButtonStyle.Primary, modifier = Modifier.focusRequester(main))
                }
                if (status.lost) CobaltButton("Set it up again", onClick = onAgain, style = ButtonStyle.Primary, modifier = Modifier.focusRequester(main))
                else CobaltButton("Upgrade or set up again", onClick = onAgain)
                if (!status.lost) CobaltButton("Clients and restrictions", onClick = vm::openControl)
                // Reaching the portals without the proxy is for the primary client, and those it lets.
                if (status.control.mayLeave) {
                    if (status.on && !status.lost) {
                        CobaltButton("Switch it off", onClick = { sure = "off" })
                    }
                    CobaltButton(
                        "Forget the VPS",
                        style = ButtonStyle.Ghost,
                        onClick = { if (status.on) sure = "forget" else vm.onVps { forget() } },
                    )
                }
            }
            if (!status.control.mayLeave) {
                Paragraph(
                    "Only the primary client, or one it allows, can switch the proxy off or forget the VPS. " +
                        (status.control.standing?.primary?.name?.takeIf { it.isNotEmpty() }?.let { "Here that is for $it to say." } ?: "Nobody is the primary yet: this client can become it."),
                )
            }
        },
        second = {
            if (!status.lost) {
                listOfNotNull(
                    "VPS" to status.target.host,
                    ("Tunnel" to if (up) "Up since ${time(status.tunnel!!.sinceMillis)}" else "Down").takeIf { status.on },
                    "Its key" to status.fingerprint,
                    "Cobalt TV there" to status.version,
                    "Settings copied" to (if (status.copiedAtMillis > 0) time(status.copiedAtMillis) else "—") + (status.copyFailure?.let { " · then: $it" } ?: ""),
                ).forEach { (name, value) ->
                    Row(Modifier.padding(bottom = 6.dp)) {
                        Text(name, style = Cobalt.Small.copy(fontSize = 15.sp), modifier = Modifier.width(130.dp))
                        Text(value, style = Cobalt.Mono.copy(fontSize = 14.sp))
                    }
                }
                Text(
                    "The Cobalt TV on the VPS has a copy of your portals and answers only on the VPS itself. It is a spare: leave it closed while " +
                        "this one plays, for your portal may allow only one screen.",
                    style = Cobalt.Small,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        },
    )
}
