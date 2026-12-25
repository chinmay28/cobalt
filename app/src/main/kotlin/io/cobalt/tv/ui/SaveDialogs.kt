package io.cobalt.tv.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import io.cobalt.stalker.Channel
import io.cobalt.transfers.TransferJob
import io.cobalt.tv.AppViewModel
import io.cobalt.tv.Messages
import io.cobalt.tv.SaveDialog
import io.cobalt.tv.TimeText
import io.cobalt.tv.save.DownloadPlan
import io.cobalt.tv.save.DownloadPlanner
import io.cobalt.tv.save.Names
import io.cobalt.tv.save.PlannedFile
import io.cobalt.tv.save.Sizes
import io.cobalt.tv.ui.components.ButtonStyle
import io.cobalt.tv.ui.components.CobaltButton
import io.cobalt.tv.ui.components.CobaltTab
import io.cobalt.tv.ui.components.Overlay
import io.cobalt.tv.ui.components.rememberNow
import io.cobalt.tv.ui.theme.Cobalt
import io.cobalt.tv.ui.theme.LocalLayout

private val time = TimeText()

/** Whatever is being asked before something is saved, over the screen on show. */
@Composable
fun SaveDialogs(vm: AppViewModel) {
    when (val dialog = vm.dialog) {
        null -> Unit
        SaveDialog.Download -> {
            val plan by vm.downloadPlan.collectAsState()
            plan?.let { DownloadPreview(vm, it) }
        }
        is SaveDialog.Record -> RecordDialog(vm, dialog.channel)
        SaveDialog.NoShare -> NoShareDialog(vm)
    }
}

/** Puts the remote's focus on [requester] once it is on screen; a finger needs none. */
@Composable
private fun FocusOn(requester: FocusRequester, key: Any? = Unit) {
    val touch = LocalLayout.current.touch
    LaunchedEffect(key) {
        if (touch) return@LaunchedEffect
        withFrameNanos { }
        runCatching { requester.requestFocus() }
    }
}

@Composable
private fun Kicker(text: String) {
    Text(text.uppercase(), fontSize = 12.sp, letterSpacing = 1.2.sp, color = Cobalt.AccentBright, fontWeight = FontWeight.SemiBold)
}

/**
 * A download before it starts: what is being saved, how many files that is
 * and how much, where they go. The numbers fill in as the folder is walked
 * and each file's link is asked for its length.
 */
@Composable
private fun DownloadPreview(vm: AppViewModel, plan: DownloadPlan) {
    val saveTo by vm.saveTo.collectAsState()
    val download = remember { FocusRequester() }
    val cancel = remember { FocusRequester() }
    var replace by remember { mutableStateOf(false) }
    Overlay(onDismiss = vm::dismissDialog) {
        Kicker("Save to SAND")
        Text(plan.title, style = Cobalt.H1, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))

        Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(36.dp)) {
            Figure(if (plan.files.size == 1) "file" else "files", plan.files.size.toString() + if (plan.listing) "…" else "")
            Figure(
                "in all",
                when {
                    plan.listing || plan.files.isEmpty() -> "…"
                    plan.bytes == 0L && !plan.measuring -> "Unknown"
                    else -> Sizes.bytes(plan.bytes) + if (plan.measuring || plan.unknown > 0) " +" else ""
                },
            )
        }
        Text(status(plan), style = Cobalt.Small.copy(color = if (plan.error != null) Cobalt.Warn else Cobalt.Muted), modifier = Modifier.padding(top = 8.dp))

        if (plan.files.isNotEmpty()) {
            Column(Modifier.padding(top = 14.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                plan.files.take(SHOWN).forEach { FileLine(it) }
                if (plan.files.size > SHOWN) Text("and ${plan.files.size - SHOWN} more", style = Cobalt.Small)
            }
        }

        Text("To", style = Cobalt.Small, modifier = Modifier.padding(top = 14.dp))
        Text(
            destination(saveTo.share?.folder.orEmpty(), plan),
            fontFamily = FontFamily.Monospace,
            fontSize = 13.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            "Sent to SAND as it is read, in parts; nothing is kept on this device. It carries on with the app closed, " +
                "and picks up from the last whole part if the network drops.",
            style = Cobalt.Small,
            modifier = Modifier.padding(top = 10.dp),
        )
        Text(replaceNote(replace), style = Cobalt.Small, modifier = Modifier.padding(top = 10.dp))

        // The box wraps under the buttons where a phone has no room for it beside them.
        FlowRow(
            Modifier.padding(top = 18.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CobaltButton(
                if (plan.files.size > 1) "Download ${plan.files.size} files" else "Download",
                onClick = { vm.confirmDownload(replace) },
                style = ButtonStyle.Primary,
                enabled = plan.ready,
                modifier = Modifier.focusRequester(download),
            )
            CobaltButton("Cancel", onClick = vm::dismissDialog, modifier = Modifier.focusRequester(cancel))
            CobaltButton(
                replaceLabel(replace),
                onClick = { replace = !replace },
                modifier = Modifier.semantics {
                    role = Role.Checkbox
                    toggleableState = if (replace) ToggleableState.On else ToggleableState.Off
                },
            )
        }
    }
    FocusOn(if (plan.ready) download else cancel, key = plan.ready)
}

/** The box that has files SAND already holds sent again: ticked or not, at the end of the row. */
internal fun replaceLabel(replace: Boolean): String = (if (replace) "☑" else "☐") + " Replace existing files"

/** What becomes of a file SAND already has, as the box stands. */
internal fun replaceNote(replace: Boolean): String =
    if (replace) {
        "Every file is sent, and takes the place of one of the same name already on SAND."
    } else {
        "A file SAND already has, with the same name and size, is skipped."
    }

private const val SHOWN = 4

private fun status(plan: DownloadPlan): String = when {
    plan.error != null -> "${Messages.portal(plan.error).title}. " +
        if (plan.files.isEmpty()) "Nothing could be listed." else "The files found so far can still be saved."
    plan.listing -> "Looking through the folder…"
    plan.files.isEmpty() -> "Nothing here to save."
    plan.measuring -> "Asking the portal how large each file is: ${plan.sized} of ${plan.files.size}. No need to wait."
    plan.truncated -> "Only the first ${DownloadPlanner.MAX_FILES} files: a folder this large is best saved a part at a time."
    plan.unknown == plan.files.size -> "The portal does not say how large " + (if (plan.files.size == 1) "it is." else "they are.")
    plan.unknown > 0 -> "${plan.unknown} more of a size the portal does not give."
    else -> "Every file sized."
}

/** Where the plan's files land: the share, the section, and the one folder they share, if they do. */
private fun destination(share: String, plan: DownloadPlan): String {
    val common = plan.files.map { it.folders }.distinct().singleOrNull().orEmpty()
    return share + (listOf(plan.section.title) + common).joinToString("/") { Names.safe(it) } + "/"
}

@Composable
private fun Figure(label: String, value: String) {
    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(value, fontSize = 30.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace)
        Text(label, style = Cobalt.Lede, modifier = Modifier.padding(bottom = 4.dp))
    }
}

@Composable
private fun FileLine(file: PlannedFile) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            (file.folders.takeLast(1) + file.item.title).joinToString(" › "),
            fontSize = 14.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            when {
                !file.sized -> "…"
                file.bytes == null -> "size unknown"
                else -> Sizes.bytes(file.bytes)
            },
            style = Cobalt.Small,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
        )
    }
}

/**
 * How long to record a channel for. The lengths people ask for, a quarter of
 * an hour more or less, and to the end of what is on now when the guide knows.
 * While the channel is already being recorded: when it ends, and a way to stop.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecordDialog(vm: AppViewModel, channel: Channel) {
    val jobs by vm.transfers.collectAsState()
    val recording = vm.recordingOf(channel, jobs)
    if (recording != null) return Recording(vm, channel, recording)

    val session = vm.session ?: return
    val now = rememberNow(10_000)
    val guide = rememberGuide(session, channel.id)
    val current = guide?.firstOrNull { it.startMillis <= now && now < it.endMillis }
    val toEnd = current?.let { (((it.endMillis - now) + 59_999) / 60_000).toInt() }?.takeIf { it in 1..MAX_MINUTES }
    var minutes by remember { mutableIntStateOf(60) }
    val first = remember { FocusRequester() }

    Overlay(onDismiss = vm::dismissDialog) {
        Kicker("Record to SAND")
        Text(channel.name, style = Cobalt.H1, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
        if (current != null) Text("On now: ${current.title}  ·  ${time.range(current)}", style = Cobalt.Lede, maxLines = 1, overflow = TextOverflow.Ellipsis)

        Text("For how long", style = Cobalt.Small, modifier = Modifier.padding(top = 16.dp, bottom = 6.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            LENGTHS.forEachIndexed { i, length ->
                CobaltTab(
                    Sizes.minutes(length),
                    selected = minutes == length,
                    onClick = { minutes = length },
                    modifier = if (i == 1) Modifier.focusRequester(first) else Modifier,
                )
            }
            if (toEnd != null) {
                CobaltTab("To the end of the programme", selected = minutes == toEnd && toEnd !in LENGTHS, onClick = { minutes = toEnd })
            }
        }
        Row(
            Modifier.padding(top = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            CobaltButton("− 15 min", onClick = { minutes = (minutes - STEP).coerceAtLeast(STEP) }, compact = true)
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(Sizes.minutes(minutes), fontSize = 26.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace)
                Text("until ${time.clock(now + minutes * 60_000L)}", style = Cobalt.Small)
            }
            CobaltButton("+ 15 min", onClick = { minutes = (minutes + STEP).coerceAtMost(MAX_MINUTES) }, compact = true)
        }
        Text(
            "Recorded as it is broadcast, straight to Recordings on SAND, with the app closed or the TV on something else. " +
                "A recording is a stream of its own: on an account that allows one at a time, the channel on screen may stop.",
            style = Cobalt.Small,
            modifier = Modifier.padding(top = 14.dp),
        )
        Row(Modifier.padding(top = 18.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CobaltButton("● Start recording", onClick = { vm.record(channel, minutes) }, style = ButtonStyle.Primary)
            CobaltButton("Cancel", onClick = vm::dismissDialog)
        }
    }
    FocusOn(first)
}

private val LENGTHS = listOf(30, 60, 120, 180)
private const val STEP = 15
private const val MAX_MINUTES = 12 * 60

@Composable
private fun Recording(vm: AppViewModel, channel: Channel, job: TransferJob) {
    val now = rememberNow(5_000)
    val keep = remember { FocusRequester() }
    Overlay(onDismiss = vm::dismissDialog) {
        Kicker("● Recording")
        Text(channel.name, style = Cobalt.H1, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
        Text(
            listOfNotNull(
                job.endsAt?.let { "Until ${time.clock(it)}" },
                job.endsAt?.takeIf { it > now }?.let { "${Sizes.left(it - now)} left" },
                "${Sizes.bytes(job.sent)} saved",
            ).joinToString("  ·  "),
            style = Cobalt.Lede,
            modifier = Modifier.padding(top = 6.dp),
        )
        Text("Stopping keeps what has been recorded so far.", style = Cobalt.Small, modifier = Modifier.padding(top = 10.dp))
        Row(Modifier.padding(top = 18.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CobaltButton("Keep recording", onClick = vm::dismissDialog, style = ButtonStyle.Primary, modifier = Modifier.focusRequester(keep))
            CobaltButton("■ Stop recording", onClick = { vm.stopRecording(job); vm.dismissDialog() })
            CobaltButton("Downloads", onClick = vm::openTransfers, style = ButtonStyle.Ghost)
        }
    }
    FocusOn(keep)
}

@Composable
private fun NoShareDialog(vm: AppViewModel) {
    val settings = remember { FocusRequester() }
    Overlay(onDismiss = vm::dismissDialog) {
        Kicker("Save to SAND")
        Text("Nowhere to save to yet", style = Cobalt.H1, modifier = Modifier.padding(top = 4.dp))
        Text(
            "Cobalt TV saves films and recordings straight to SAND Harbor's WebDAV share on your network. " +
                "Give it the share's address and password in Settings, then come back.",
            style = Cobalt.Lede,
            modifier = Modifier.padding(top = 8.dp),
        )
        Row(Modifier.padding(top = 18.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CobaltButton("Open Settings", onClick = { vm.dismissDialog(); vm.openSettings() }, style = ButtonStyle.Primary, modifier = Modifier.focusRequester(settings))
            CobaltButton("Cancel", onClick = vm::dismissDialog)
        }
    }
    FocusOn(settings)
}
