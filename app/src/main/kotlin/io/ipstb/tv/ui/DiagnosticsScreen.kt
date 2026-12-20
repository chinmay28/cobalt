package io.ipstb.tv.ui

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
import io.ipstb.stalker.DiagnosticsLog
import io.ipstb.tv.AppViewModel
import io.ipstb.tv.BuildConfig
import io.ipstb.tv.DiagnosticsCard
import io.ipstb.tv.DiagnosticsText
import io.ipstb.tv.Screen
import io.ipstb.tv.ui.components.Brand
import io.ipstb.tv.ui.components.ButtonStyle
import io.ipstb.tv.ui.components.SandButton
import io.ipstb.tv.ui.components.SandSurface
import io.ipstb.tv.ui.theme.Sand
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

    Column(Modifier.fillMaxSize().background(Sand.Bg).padding(Sand.ScreenPadding)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Brand()
            Spacer(Modifier.weight(1f))
            SandButton("Clear", onClick = vm::clearDiagnostics, style = ButtonStyle.Ghost)
            Spacer(Modifier.padding(start = 12.dp))
            SandButton("Back", onClick = { vm.closeDiagnostics(here) }, style = ButtonStyle.Primary, modifier = Modifier.focusRequester(back))
        }
        Text("Diagnostics", style = Sand.H1, modifier = Modifier.padding(top = 14.dp))
        Text(
            "ipstb ${BuildConfig.VERSION_NAME} · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} · " +
                TimeZone.getDefault().id,
            style = Sand.Small,
            modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
        )
        if (entries.isEmpty()) {
            Text("Nothing yet. Log in to a portal, then come back here.", style = Sand.Lede)
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            items(entries) { entry ->
                EntryCard(text.card(entry))
            }
        }
    }
    LaunchedEffect(Unit) { runCatching { back.requestFocus() } }
}

@Composable
private fun EntryCard(card: DiagnosticsCard) {
    SandSurface(onClick = {}, focusedScale = 1f, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(card.time, style = Sand.Mono.copy(fontSize = 13.sp, color = Sand.Muted))
                Text(
                    card.title,
                    fontSize = 16.sp,
                    fontWeight = if (card.status != null) FontWeight.SemiBold else FontWeight.Normal,
                    modifier = Modifier.padding(start = 12.dp).weight(1f),
                )
                card.status?.let {
                    Text(it, style = Sand.Mono.copy(fontSize = 13.sp, color = if (card.failed) Sand.Error else Sand.Muted))
                }
            }
            card.sections.forEach { (heading, lines) ->
                Text(heading, style = Sand.Small, modifier = Modifier.padding(top = 8.dp, bottom = 2.dp))
                lines.forEach { line -> Text(line, style = Sand.Mono.copy(fontSize = 13.sp, lineHeight = 18.sp)) }
            }
        }
    }
}
