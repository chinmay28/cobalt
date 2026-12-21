package io.cobalt.tv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import io.cobalt.transfers.Kind
import io.cobalt.transfers.State
import io.cobalt.transfers.TransferJob
import io.cobalt.tv.AppViewModel
import io.cobalt.tv.Screen
import io.cobalt.tv.save.Sizes
import io.cobalt.tv.save.TransferText
import io.cobalt.tv.ui.components.Brand
import io.cobalt.tv.ui.components.ButtonStyle
import io.cobalt.tv.ui.components.CobaltButton
import io.cobalt.tv.ui.components.ProgressLine
import io.cobalt.tv.ui.components.RemoteHint
import io.cobalt.tv.ui.components.rememberNow
import io.cobalt.tv.ui.theme.Cobalt
import io.cobalt.tv.ui.theme.LocalLayout
import io.cobalt.tv.ui.theme.screenPadding

/**
 * Everything being saved to SAND: what is on its way, with how far it has
 * got, then what is waiting, then what is done or went wrong. Each can be
 * cancelled, tried again, or taken off the list.
 */
@Composable
fun TransfersScreen(vm: AppViewModel, here: Screen.Transfers) {
    val jobs by vm.transfers.collectAsState()
    val saveTo by vm.saveTo.collectAsState()
    val now = rememberNow(1_000)
    val back = remember { FocusRequester() }
    val layout = LocalLayout.current
    BackHandler { vm.closeTransfers(here) }

    val ordered = remember(jobs) { order(jobs) }
    val finished = jobs.count { !it.active }

    Column(Modifier.fillMaxSize().background(Cobalt.Bg).padding(Cobalt.screenPadding)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Brand(size = if (layout.compact) 24.dp else 28.dp, fontSize = if (layout.compact) 17 else 19)
            Spacer(Modifier.weight(1f))
            if (finished > 0) CobaltButton("Clear finished", onClick = vm::clearFinishedTransfers, style = ButtonStyle.Ghost, compact = true)
            CobaltButton("Back", onClick = { vm.closeTransfers(here) }, style = ButtonStyle.Primary, compact = layout.compact, modifier = Modifier.focusRequester(back))
        }
        Text("Downloads", style = Cobalt.H1, modifier = Modifier.padding(top = 14.dp))
        Text(
            saveTo.share?.let { "${summary(jobs)}  ·  to ${it.folder}" } ?: "Nowhere to save to yet: set SAND's share in Settings.",
            style = Cobalt.Lede,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 2.dp, bottom = 12.dp),
        )
        if (ordered.isEmpty()) {
            Empty(layout.touch, Modifier.weight(1f))
        } else {
            LazyColumn(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(vertical = 4.dp, horizontal = if (layout.compact) 0.dp else 6.dp),
            ) {
                // Not keyed by job: a list that followed a file as it finished would
                // scroll away from the one under way.
                items(ordered) { job -> TransferRow(vm, job, now, layout.compact) }
            }
        }
        RemoteHint("OK  Cancel, try again or remove     Back  Return")
    }
    LaunchedEffect(Unit) { if (!layout.touch) runCatching { back.requestFocus() } }
}

/** Under way first, then waiting in the order they will go, then the rest, newest first. */
internal fun order(jobs: List<TransferJob>): List<TransferJob> {
    val rank = { job: TransferJob ->
        when (job.state) {
            State.RUNNING, State.STORING -> 0
            State.QUEUED -> 1
            else -> 2
        }
    }
    return jobs.filter { rank(it) == 0 } +
        jobs.filter { rank(it) == 1 } +
        jobs.filter { rank(it) == 2 }.sortedByDescending { it.finishedAt ?: it.createdAt }
}

/** "1 saving · 3 waiting · 12 done · 1 failed", leaving out what there is none of. */
internal fun summary(jobs: List<TransferJob>): String {
    fun count(vararg states: State) = jobs.count { it.state in states }
    val speed = jobs.filter { it.state == State.RUNNING }.sumOf { it.bytesPerSecond }
    val parts = listOfNotNull(
        count(State.RUNNING, State.STORING).takeIf { it > 0 }?.let { "$it under way" + if (speed > 0) " at ${Sizes.speed(speed)}" else "" },
        count(State.QUEUED).takeIf { it > 0 }?.let { "$it waiting" },
        count(State.DONE).takeIf { it > 0 }?.let { "$it saved" },
        count(State.FAILED).takeIf { it > 0 }?.let { "$it failed" },
    )
    return if (parts.isEmpty()) "Nothing under way" else parts.joinToString(" · ")
}

@Composable
private fun Empty(touch: Boolean, modifier: Modifier) {
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Text("Nothing saved yet", style = Cobalt.H2)
        Text(
            if (touch) {
                "Press and hold a film, a series or a season in the Video club to save it to SAND, or tap Download all " +
                    "for the whole list. Tap ● Record while watching a channel to record it."
            } else {
                "Hold OK on a film, a series or a season in the Video club to save it to SAND, or choose Download all " +
                    "for the whole list. Hold OK while watching a channel to record it."
            },
            style = Cobalt.Lede,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 520.dp).padding(top = 6.dp),
        )
    }
}

@Composable
private fun TransferRow(vm: AppViewModel, job: TransferJob, now: Long, compact: Boolean) {
    val shape = RoundedCornerShape(10.dp)
    val failed = job.state == State.FAILED
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Cobalt.Surface)
            .border(1.dp, if (job.state == State.RUNNING || job.state == State.STORING) Cobalt.Accent else Cobalt.Border, shape)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                when {
                    job.state == State.DONE -> "✓"
                    job.kind == Kind.LIVE -> "●"
                    else -> "↓"
                },
                fontSize = 20.sp,
                color = when {
                    failed -> Cobalt.Warn
                    job.kind == Kind.LIVE && job.active -> Cobalt.Error
                    job.active || job.state == State.DONE -> Cobalt.AccentBright
                    else -> Cobalt.Faint
                },
                modifier = Modifier.width(22.dp),
                textAlign = TextAlign.Center,
            )
            Column(Modifier.weight(1f)) {
                Text(job.title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    if (job.kind == Kind.LIVE) "Recording  ·  ${job.path.joinToString("/")}" else job.path.joinToString("/"),
                    style = Cobalt.Small,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            // How fast it is going, where the eye lands: beside the title, in figures that do not jump about.
            if (job.state == State.RUNNING) {
                Text(
                    TransferText.speed(job) ?: "starting…",
                    fontSize = if (compact) 15.sp else 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.Monospace,
                    color = if (job.bytesPerSecond > 0) Cobalt.AccentBright else Cobalt.Faint,
                    maxLines = 1,
                    softWrap = false,
                )
            }
            if (!compact) Actions(vm, job)
        }
        TransferText.fraction(job, now)?.takeIf { job.active && (job.state != State.QUEUED || job.sent > 0) }?.let {
            ProgressLine(it, Modifier.fillMaxWidth().padding(top = 8.dp), height = 4.dp)
        }
        Text(
            TransferText.progress(job, now, withSpeed = false),
            style = Cobalt.Small.copy(color = if (failed) Cobalt.Warn else Cobalt.Muted),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )
        if (compact) Row(Modifier.padding(top = 8.dp)) { Actions(vm, job) }
    }
}

@Composable
private fun Actions(vm: AppViewModel, job: TransferJob) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        when {
            // A recording stopped is kept as far as it got; cancelled, it is thrown away.
            job.kind == Kind.LIVE && job.state == State.RUNNING -> {
                CobaltButton("Stop and keep", onClick = { vm.stopRecording(job) }, compact = true)
                CobaltButton("Cancel", onClick = { vm.cancelTransfer(job) }, style = ButtonStyle.Ghost, compact = true)
            }
            job.active -> CobaltButton("Cancel", onClick = { vm.cancelTransfer(job) }, compact = true)
            job.state == State.DONE -> CobaltButton("Remove", onClick = { vm.removeTransfer(job) }, style = ButtonStyle.Ghost, compact = true)
            else -> {
                if (job.kind == Kind.FILE && job.retryable) CobaltButton("Try again", onClick = { vm.retryTransfer(job) }, compact = true)
                CobaltButton("Remove", onClick = { vm.removeTransfer(job) }, style = ButtonStyle.Ghost, compact = true)
            }
        }
    }
}
