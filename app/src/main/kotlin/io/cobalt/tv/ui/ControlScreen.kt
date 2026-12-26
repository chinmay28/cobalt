package io.cobalt.tv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import io.cobalt.tv.AppViewModel
import io.cobalt.tv.ControlModel
import io.cobalt.tv.ControlText
import io.cobalt.tv.ControlUi
import io.cobalt.tv.RuledPortal
import io.cobalt.tv.Screen
import io.cobalt.tv.WatchedRow
import io.cobalt.tv.WatchedUi
import io.cobalt.tv.ui.components.AdaptiveColumns
import io.cobalt.tv.ui.components.Brand
import io.cobalt.tv.ui.components.ButtonStyle
import io.cobalt.tv.ui.components.CobaltButton
import io.cobalt.tv.ui.components.CobaltSurface
import io.cobalt.tv.ui.components.CobaltTab
import io.cobalt.tv.ui.components.TvTextField
import io.cobalt.tv.ui.theme.Cobalt
import io.cobalt.tv.ui.theme.LocalLayout
import io.cobalt.tv.ui.theme.screenPadding
import io.cobalt.vps.ClientView
import io.cobalt.vps.Control
import io.cobalt.vps.Policy
import io.cobalt.vps.PolicyCategory
import java.text.DateFormat
import java.util.Date

/** What the screen is showing of the clients. */
private sealed interface Showing {
    data object Overview : Showing
    data class Client(val id: String) : Showing
    data class Editor(val policy: Policy) : Showing
    data object Watched : Showing
}

/**
 * The clients that go by the VPS: who is the primary and whether this one
 * can be; and for the primary, each client with the policy it is under and
 * whether it may go straight, the policies, and what was watched.
 */
@Composable
fun ControlScreen(vm: AppViewModel, model: ControlModel, here: Screen.Control) {
    val ui by model.ui.collectAsState()
    var showing by remember { mutableStateOf<Showing>(Showing.Overview) }
    val main = remember { FocusRequester() }
    val touch = LocalLayout.current.touch
    // Only one in charge (the primary, or anyone while nobody is) has more than the first page.
    val shown = if (ui.standing?.inCharge == true) showing else Showing.Overview
    val leave = {
        when (shown) {
            Showing.Overview -> vm.closeControl(here)
            Showing.Watched -> {
                model.closeWatched()
                showing = Showing.Overview
            }
            else -> showing = Showing.Overview
        }
    }
    BackHandler(onBack = leave)

    Column(Modifier.fillMaxSize().background(Cobalt.Bg).padding(Cobalt.screenPadding)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Brand()
            Spacer(Modifier.weight(1f))
            CobaltButton("Back", onClick = leave, style = ButtonStyle.Ghost)
        }
        val title = when (shown) {
            Showing.Overview -> "Clients and restrictions"
            is Showing.Client -> ui.clients.firstOrNull { it.id == shown.id }?.name ?: "Client"
            is Showing.Editor -> if (shown.policy.id.isEmpty()) "New policy" else "Policy"
            Showing.Watched -> "What was watched"
        }
        Text(title, style = Cobalt.H1, modifier = Modifier.padding(top = 14.dp, bottom = 10.dp))
        ui.failure?.let { Text(ControlText.refusal(it), style = Cobalt.Lede.copy(color = Cobalt.Warn), modifier = Modifier.padding(bottom = 10.dp)) }
        when (shown) {
            Showing.Overview -> Overview(vm, model, ui, main) { showing = it }
            is Showing.Client -> ui.clients.firstOrNull { it.id == shown.id }?.let { client ->
                ClientPage(model, ui, client, main, onWatched = { model.watched(client.id); showing = Showing.Watched }, onDone = { showing = Showing.Overview })
            } ?: LaunchedEffect(Unit) { showing = Showing.Overview }
            is Showing.Editor -> Editor(vm, shown.policy, main, onSave = { model.save(it); showing = Showing.Overview }, onDelete = { model.delete(shown.policy.id); showing = Showing.Overview })
            Showing.Watched -> ui.watched?.let { Watched(model, ui, it, main) }
        }
    }
    LaunchedEffect(shown::class) {
        withFrameNanos { }
        if (!touch) runCatching { main.requestFocus() }
    }
}

@Composable
private fun Paragraph(text: String) {
    Text(text, style = Cobalt.Lede, modifier = Modifier.padding(bottom = 10.dp))
}

@Composable
private fun Heading(text: String) {
    Text(text, style = Cobalt.H2, modifier = Modifier.padding(top = 14.dp, bottom = 8.dp))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Buttons(content: @Composable () -> Unit) {
    FlowRow(
        Modifier.padding(top = 6.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) { content() }
}

/** A line to press: a name, and what there is to say of it under it. Tall enough for a finger. */
@Composable
private fun Line(title: String, under: String, modifier: Modifier = Modifier, onClick: () -> Unit = {}) {
    CobaltSurface(onClick = onClick, modifier = modifier.fillMaxWidth().padding(bottom = 8.dp).heightIn(min = 52.dp), focusedScale = 1.02f) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
            Text(title, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (under.isNotEmpty()) Text(under, style = Cobalt.Small, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun Overview(vm: AppViewModel, model: ControlModel, ui: ControlUi, main: FocusRequester, show: (Showing) -> Unit) {
    val standing = ui.standing
    if (standing == null) {
        Paragraph(if (ui.loading) "Asking the VPS…" else "The VPS has not said how this client stands.")
        Buttons { CobaltButton("Ask again", onClick = model::refresh, modifier = Modifier.focusRequester(main)) }
        return
    }
    val now = remember(standing) { System.currentTimeMillis() }
    val primacy = ControlText.primacy(standing, now)
    val sections = remember { mapOf("vod" to "Video club", "series" to "Series", "audioclub" to "Audio club") }
    AdaptiveColumns(
        first = {
            Text(primacy.title, style = Cobalt.H2.copy(color = if (primacy.isPrimary) Cobalt.AccentBright else Cobalt.Text), modifier = Modifier.padding(bottom = 6.dp))
            Paragraph(primacy.body)
            Paragraph(
                standing.policy?.let { "Here, lists and searches are narrowed by “${it.name}”: ${ControlText.narrows(it, sections)}. Nothing is refused to play." }
                    ?: "Nothing is narrowed on this client.",
            )
            Paragraph(
                if (standing.direct) "This client may switch the proxy off and reach the portals straight from here."
                else "This client reaches the portals by the VPS only: the proxy cannot be switched off here.",
            )
            Buttons {
                if (primacy.canClaim) CobaltButton("Become the primary", onClick = model::claim, style = ButtonStyle.Primary, modifier = Modifier.focusRequester(main))
                if (primacy.inCharge) CobaltButton("What was watched", onClick = { model.watched(); show(Showing.Watched) }, style = if (primacy.canClaim) ButtonStyle.Normal else ButtonStyle.Primary, modifier = if (primacy.canClaim) Modifier else Modifier.focusRequester(main))
                if (primacy.isPrimary) CobaltButton("Step down", onClick = model::resign)
                CobaltButton("Ask again", onClick = model::refresh, modifier = if (primacy.canClaim || primacy.inCharge) Modifier else Modifier.focusRequester(main))
            }
            Text(
                "A policy narrows what is listed and what a search finds, to the categories it names. Each client keeps to it itself; " +
                    "the VPS carries connections and cannot see what is in them.",
                style = Cobalt.Small,
            )
        },
        second = {
            if (primacy.inCharge) {
                Heading("Clients")
                ui.clients.forEach { client ->
                    val policy = ui.policies.firstOrNull { it.id == client.policy }?.name
                    Line(
                        client.name.ifEmpty { client.id } + if (client.primary) " (this one, the primary)" else if (client.id == standing.client.id) " (this one)" else "",
                        listOf(
                            policy?.let { "Under “$it”" } ?: "No policy",
                            if (client.primary || client.direct) "may go straight" else "by the VPS only",
                            "last accessed ${ControlText.ago(client.accessed, now)}",
                        ).joinToString(" · "),
                    ) { show(Showing.Client(client.id)) }
                }
                Heading("Policies")
                ui.policies.forEach { policy -> Line(policy.name, ControlText.narrows(policy, sections)) { show(Showing.Editor(policy)) } }
                if (ui.policies.isEmpty()) Paragraph("None yet.")
                Buttons { CobaltButton("New policy", onClick = { show(Showing.Editor(Policy(name = ""))) }) }
            }
        },
    )
}

@Composable
private fun ClientPage(model: ControlModel, ui: ControlUi, client: ClientView, main: FocusRequester, onWatched: () -> Unit, onDone: () -> Unit) {
    var sure by remember { mutableStateOf(false) }
    val now = remember { System.currentTimeMillis() }
    AdaptiveColumns(
        first = {
            val moment = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
            ControlText.metrics(client, now) { moment.format(Date(it)) }.forEach { (name, value) ->
                Row(Modifier.padding(bottom = 6.dp)) {
                    Text(name, style = Cobalt.Small.copy(fontSize = 15.sp), modifier = Modifier.width(130.dp))
                    Text(value, fontSize = 15.sp)
                }
            }
            Text(
                "Last accessed is when it last played something by the VPS. A primary keeps its part for a week from then.",
                style = Cobalt.Small, modifier = Modifier.padding(top = 4.dp),
            )
            Heading("Policy")
            Buttons {
                CobaltTab("None", selected = client.policy.isEmpty(), onClick = { model.assign(client.id, "") }, modifier = Modifier.focusRequester(main))
                ui.policies.forEach { policy -> CobaltTab(policy.name, selected = client.policy == policy.id, onClick = { model.assign(client.id, policy.id) }) }
            }
            if (ui.policies.isEmpty()) Paragraph("There are no policies yet. Write one first.")
        },
        second = {
            Heading("Without the proxy")
            if (client.primary) {
                Paragraph("The primary client may always switch the proxy off and reach the portals straight.")
            } else {
                Paragraph("Whether this client may switch the proxy off and reach the portals straight from where it is.")
                Buttons {
                    CobaltTab("By the VPS only", selected = !client.direct, onClick = { model.allowDirect(client.id, false) })
                    CobaltTab("May go straight", selected = client.direct, onClick = { model.allowDirect(client.id, true) })
                }
            }
            Buttons {
                CobaltButton("What it watched", onClick = onWatched)
                if (!client.primary) {
                    if (sure) {
                        CobaltButton("Yes, forget it", style = ButtonStyle.Primary, onClick = { model.remove(client.id); onDone() })
                        CobaltButton("Keep it", onClick = { sure = false })
                    } else {
                        CobaltButton("Forget this client", onClick = { sure = true }, style = ButtonStyle.Ghost)
                    }
                }
            }
            if (sure) Paragraph("It comes back, under no policy, the next time it goes by the VPS.")
        },
    )
}

@Composable
private fun Editor(vm: AppViewModel, policy: Policy, main: FocusRequester, onSave: (Policy) -> Unit, onDelete: () -> Unit) {
    var draft by remember(policy) { mutableStateOf(policy) }
    var portal by remember { mutableStateOf<RuledPortal?>(null) }
    var asked by remember { mutableStateOf(false) }
    var tried by remember { mutableStateOf(false) }
    var sure by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        portal = vm.ruledPortal()
        asked = true
    }
    val open = portal
    AdaptiveColumns(
        first = {
            TvTextField("Name", draft.name, { draft = draft.copy(name = it) }, placeholder = "Kids", error = "Required".takeIf { tried && draft.name.isBlank() }, outerRequester = main)
            Buttons {
                CobaltButton("Save", style = ButtonStyle.Primary, onClick = { tried = true; if (draft.name.isNotBlank()) onSave(draft.copy(name = draft.name.trim())) })
                if (policy.id.isNotEmpty()) {
                    if (sure) {
                        CobaltButton("Yes, delete it", onClick = onDelete)
                        CobaltButton("Keep it", onClick = { sure = false })
                    } else {
                        CobaltButton("Delete", onClick = { sure = true }, style = ButtonStyle.Ghost)
                    }
                }
            }
            if (sure) Paragraph("The clients under it are then under none.")
            Paragraph(
                "A section narrowed to some categories lists those and searches within them, and nothing else of it. A section left as " +
                    "it is lists everything. Playing is never refused.",
            )
            val others = draft.rules.filter { it.portal != open?.key }
            if (others.isNotEmpty()) {
                Heading("Other portals")
                others.forEach { rule ->
                    val what = ControlText.narrows(Policy(name = "", rules = listOf(rule)), mapOf("vod" to "Video club", "series" to "Series", "audioclub" to "Audio club"))
                    Line(rule.portalName.ifEmpty { rule.portal }, "$what. Press to lift.") { draft = draft.with(rule.portal, rule.portalName, rule.section, null) }
                }
            }
        },
        second = {
            when {
                open == null && asked -> Paragraph("Open a portal to choose which of its categories this policy lists.")
                open == null -> Paragraph("Fetching the categories…")
                else -> {
                    Text(open.name, style = Cobalt.H2)
                    open.sections.forEach { section ->
                        val rule = draft.rule(open.key, section.section)
                        Heading(section.title)
                        Buttons {
                            CobaltTab("Everything", selected = rule == null, onClick = { draft = draft.with(open.key, open.name, section.section, null) })
                            CobaltTab("Only these", selected = rule != null, onClick = { if (rule == null) draft = draft.with(open.key, open.name, section.section, emptyList()) })
                        }
                        if (rule != null) {
                            val chosen = rule.categories.map { it.id }.toSet()
                            // What was chosen and is no longer the portal's stays to be seen, and taken out.
                            val all = section.categories + rule.categories.filter { c -> section.categories.none { it.id == c.id } }
                            Buttons {
                                all.forEach { category ->
                                    val on = category.id in chosen
                                    CobaltTab(
                                        (if (on) "✓ " else "") + category.title.ifEmpty { category.id },
                                        selected = on,
                                        onClick = {
                                            val next = if (on) rule.categories.filter { it.id != category.id } else rule.categories + PolicyCategory(category.id, category.title)
                                            draft = draft.with(open.key, open.name, section.section, next)
                                        },
                                    )
                                }
                            }
                            if (all.isEmpty()) Paragraph("This portal has no categories here.")
                            else if (chosen.isEmpty()) Paragraph("None chosen: this section lists nothing.")
                        }
                    }
                }
            }
        },
    )
}

@Composable
private fun Watched(model: ControlModel, ui: ControlUi, watched: WatchedUi, main: FocusRequester) {
    val day = remember { DateFormat.getDateInstance(DateFormat.FULL) }
    val time = remember { DateFormat.getTimeInstance(DateFormat.SHORT) }
    val rows = remember(watched.entries) { ControlText.byDay(watched.entries) { day.format(Date(it)) } }
    val whose = ui.clients.firstOrNull { it.id == watched.client }?.name
    AdaptiveColumns(
        first = {
            Paragraph(
                (whose?.let { "By $it" } ?: "By every client") + ", newest first. What a client plays while it goes by the VPS is kept there for a year.",
            )
            Buttons {
                CobaltTab("Everyone", selected = watched.client.isEmpty(), onClick = { model.watched() }, modifier = Modifier.focusRequester(main))
                ui.clients.forEach { client -> CobaltTab(client.name.ifEmpty { client.id }, selected = watched.client == client.id, onClick = { model.watched(client.id) }) }
            }
        },
        second = {
            rows.forEach { row ->
                when (row) {
                    is WatchedRow.Day -> Heading(row.day)
                    is WatchedRow.Entry -> Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(time.format(Date(Control.millis(row.entry.at))), style = Cobalt.Small, maxLines = 1, softWrap = false, modifier = Modifier.width(76.dp))
                        Line(row.entry.title, listOf(row.entry.clientName.takeIf { watched.client.isEmpty() }.orEmpty(), ControlText.played(row.entry)).filter { it.isNotEmpty() }.joinToString(" · "))
                    }
                }
            }
            when {
                watched.loading -> Paragraph("Fetching…")
                watched.entries.isEmpty() -> Paragraph("Nothing yet.")
                watched.next != 0L -> Buttons { CobaltButton("Show earlier", onClick = model::more) }
                else -> Text("That is all of it.", style = Cobalt.Small, modifier = Modifier.padding(top = 8.dp))
            }
        },
    )
}
