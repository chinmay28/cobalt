package io.cobalt.tv.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.tv.material3.Text
import io.cobalt.tv.R
import io.cobalt.tv.cast.CastDevice
import io.cobalt.tv.cast.CastManager
import io.cobalt.tv.cast.CastRules
import io.cobalt.tv.cast.CastUi
import io.cobalt.tv.ui.theme.Cobalt

/** The cast manager, on a phone that can cast; null on a TV or without Play services. */
val LocalCast = staticCompositionLocalOf<CastManager?> { null }

/**
 * The floating cast button: a cast device to play on, or, while casting, the
 * one in use and a way to stop. Nothing where there is no Cast.
 */
@Composable
fun CastButton(modifier: Modifier = Modifier) {
    val cast = LocalCast.current ?: return
    val ui by cast.ui.collectAsState()
    if (ui == CastUi.Unavailable) return
    var open by remember { mutableStateOf(false) }
    val connected = ui is CastUi.Connected

    CobaltSurface(
        onClick = { open = true },
        modifier = modifier.size(52.dp).semantics { contentDescription = if (connected) "Casting" else "Cast" },
        shape = CircleShape,
        container = if (connected) Cobalt.Accent else Cobalt.Raised,
        border = if (connected) Cobalt.AccentBright else Cobalt.Border,
        focusedScale = 1.05f,
    ) {
        Image(
            painterResource(if (connected) R.drawable.ic_cast_connected else R.drawable.ic_cast),
            contentDescription = null,
            colorFilter = ColorFilter.tint(Cobalt.Text),
            modifier = Modifier.align(Alignment.Center).size(24.dp),
        )
    }
    if (open) CastPicker(cast, ui, onClose = { open = false })
}

@Composable
private fun CastPicker(cast: CastManager, ui: CastUi, onClose: () -> Unit) {
    val allowed by cast.allowed.collectAsState()
    if (!allowed) return CastOff(onClose)
    val devices by cast.devices.collectAsState()
    DisposableEffect(Unit) {
        cast.scanning(true)
        onDispose { cast.scanning(false) }
    }
    Dialog(onDismissRequest = onClose) {
        Column(
            Modifier
                .widthIn(max = 420.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(Cobalt.Panel)
                .padding(20.dp),
        ) {
            when (ui) {
                is CastUi.Connected -> {
                    Text("Playing on ${ui.device}", style = Cobalt.H2)
                    Text(
                        "Channels and films you choose play there. Stop casting to watch on this phone again.",
                        style = Cobalt.Lede,
                        modifier = Modifier.padding(top = 6.dp, bottom = 16.dp),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CobaltButton("Stop casting", onClick = { cast.disconnect(); onClose() }, style = ButtonStyle.Primary, compact = true)
                        CobaltButton("Close", onClick = onClose, style = ButtonStyle.Ghost, compact = true)
                    }
                }
                CastUi.Connecting -> {
                    Text("Connecting…", style = Cobalt.H2)
                    CobaltButton("Close", onClick = onClose, style = ButtonStyle.Ghost, compact = true, modifier = Modifier.padding(top = 16.dp))
                }
                else -> {
                    Text("Cast to", style = Cobalt.H2)
                    if (devices.isEmpty()) {
                        Text(
                            "Looking for Chromecasts and Google TVs on this Wi-Fi…",
                            style = Cobalt.Lede,
                            modifier = Modifier.padding(top = 6.dp, bottom = 12.dp),
                        )
                    } else {
                        LazyColumn(
                            Modifier.heightIn(max = 320.dp).padding(top = 10.dp, bottom = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            items(devices, key = { it.id }) { device -> DeviceRow(device, onClick = { cast.connect(device); onClose() }) }
                        }
                    }
                    CobaltButton("Close", onClick = onClose, style = ButtonStyle.Ghost, compact = true)
                }
            }
        }
    }
}

@Composable
private fun CastOff(onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose) {
        Column(Modifier.widthIn(max = 420.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Cobalt.Panel).padding(20.dp)) {
            Text("Casting is off", style = Cobalt.H2)
            Text(CastRules.OFF_BY_VPS, style = Cobalt.Lede, modifier = Modifier.padding(top = 6.dp, bottom = 16.dp))
            CobaltButton("Close", onClick = onClose, style = ButtonStyle.Primary, compact = true)
        }
    }
}

@Composable
private fun DeviceRow(device: CastDevice, onClick: () -> Unit) {
    CobaltSurface(onClick = onClick, modifier = Modifier.fillMaxWidth(), container = Cobalt.Surface, focusedScale = 1.02f) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Image(painterResource(R.drawable.ic_cast), null, colorFilter = ColorFilter.tint(Cobalt.AccentBright), modifier = Modifier.size(22.dp))
            Column(Modifier.padding(start = 12.dp)) {
                Text(device.name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                device.description?.let { Text(it, style = Cobalt.Small, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
    }
}

/** "Playing on <device>": over a player whose picture has gone to the TV. */
@Composable
fun CastingNotice(device: String, modifier: Modifier = Modifier) {
    Box(modifier, contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Image(painterResource(R.drawable.ic_cast_connected), null, colorFilter = ColorFilter.tint(Cobalt.AccentBright), modifier = Modifier.size(48.dp))
            Text("Playing on $device", style = Cobalt.H2, modifier = Modifier.padding(top = 10.dp))
        }
    }
}
