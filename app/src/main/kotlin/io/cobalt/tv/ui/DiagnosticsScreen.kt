package io.cobalt.tv.ui

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import io.cobalt.tv.ui.theme.LocalLayout
import io.cobalt.stalker.DiagnosticsLog
import io.cobalt.tv.AppViewModel
import io.cobalt.tv.BuildConfig
import io.cobalt.tv.DiagnosticsCard
import io.cobalt.tv.DiagnosticsText
import io.cobalt.tv.Screen
import io.cobalt.tv.VpsText
import io.cobalt.tv.ui.components.Brand
import io.cobalt.tv.ui.components.ButtonStyle
import io.cobalt.tv.ui.components.CobaltButton
import io.cobalt.tv.ui.components.CobaltSurface
import io.cobalt.tv.ui.theme.Cobalt
import io.cobalt.tv.ui.theme.screenPadding
import kotlinx.coroutines.delay
import java.util.TimeZone

/**
 * Everything the app said to portals and heard back, newest first, to read
 * on the TV when something fails. Each entry takes focus, so the remote's Up
 * and Down scroll through them.
 */
@Composable
fun DiagnosticsScreen(vm: AppViewModel, here: Screen.Diagnostics) {
    val back = remember { FocusRequester() }
    val log = vm.diagnostics
    var entries by remember { mutableStateOf(log.entries().asReversed()) }
    DisposableEffect(log) {
        val listener = { entries = log.entries().asReversed() }
        log.addListener(listener)
        onDispose { log.removeListener(listener) }
    }
    val text = remember { DiagnosticsText() }
    BackHandler { vm.closeDiagnostics(here) }

    Column(Modifier.fillMaxSize().background(Cobalt.Bg).padding(Cobalt.screenPadding)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Brand()
            Spacer(Modifier.weight(1f))
            CobaltButton("Clear", onClick = vm::clearDiagnostics, style = ButtonStyle.Ghost)
            Spacer(Modifier.padding(start = 12.dp))
            CobaltButton("Back", onClick = { vm.closeDiagnostics(here) }, style = ButtonStyle.Primary, modifier = Modifier.focusRequester(back))
        }
        Text("Diagnostics", style = Cobalt.H1, modifier = Modifier.padding(top = 14.dp))
        Text(
            "Cobalt TV ${BuildConfig.VERSION_NAME} · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} · " +
                TimeZone.getDefault().id,
            style = Cobalt.Small,
            modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
        )
        WhichWay(vm)
        if (entries.isEmpty()) {
            Text("Nothing yet. Log in to a portal, then come back here.", style = Cobalt.Lede)
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            items(entries) { entry ->
                EntryCard(text.card(entry))
            }
        }
    }
    val touch = LocalLayout.current.touch
    LaunchedEffect(Unit) { if (!touch) runCatching { back.requestFocus() } }
}

/** Which way the portals' connections went: a headline, the counts, and the last few. */
@Composable
private fun WhichWay(vm: AppViewModel) {
    val status by vm.vps.collectAsState()
    var ways by remember { mutableStateOf(vm.ways()) }
    LaunchedEffect(Unit) {
        while (true) {
            ways = vm.ways()
            delay(1_000)
        }
    }
    val verdict = VpsText.verdict(ways, status.tunnel)
    Column(Modifier.padding(bottom = 12.dp)) {
        Text(
            verdict.title,
            style = Cobalt.H2.copy(color = if (verdict.bad) Cobalt.Warn else if (verdict.good) Cobalt.AccentBright else Cobalt.Text),
        )
        Text(verdict.body, style = Cobalt.Lede)
        if (ways.viaVps) {
            Text(
                "Every connection this app makes for a portal is counted here. Your portals see ${status.target.host}. Other apps are not counted, and go as they always did.",
                style = Cobalt.Small,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        val hosts = ways.recent.asReversed().map { "${it.host}:${it.port}" + if (it.failure != null) " (did not open)" else "" }.distinct().take(3)
        if (hosts.isNotEmpty()) Text("Last: " + hosts.joinToString(", "), style = Cobalt.Mono.copy(fontSize = 13.sp, color = Cobalt.Muted), modifier = Modifier.padding(top = 2.dp))
    }
}

@Composable
private fun EntryCard(card: DiagnosticsCard) {
    CobaltSurface(onClick = {}, focusedScale = 1f, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(card.time, style = Cobalt.Mono.copy(fontSize = 13.sp, color = Cobalt.Muted))
                Text(
                    card.title,
                    fontSize = 16.sp,
                    fontWeight = if (card.status != null) FontWeight.SemiBold else FontWeight.Normal,
                    modifier = Modifier.padding(start = 12.dp).weight(1f),
                )
                card.status?.let {
                    Text(it, style = Cobalt.Mono.copy(fontSize = 13.sp, color = if (card.failed) Cobalt.Error else Cobalt.Muted))
                }
            }
            card.sections.forEach { (heading, lines) ->
                Text(heading, style = Cobalt.Small, modifier = Modifier.padding(top = 8.dp, bottom = 2.dp))
                lines.forEach { line -> Text(line, style = Cobalt.Mono.copy(fontSize = 13.sp, lineHeight = 18.sp)) }
            }
        }
    }
}
