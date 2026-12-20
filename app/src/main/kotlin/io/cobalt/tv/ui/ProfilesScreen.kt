package io.cobalt.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import io.cobalt.profiles.Profile
import io.cobalt.stalker.PortalUrl
import io.cobalt.tv.AppViewModel
import io.cobalt.tv.BuildConfig
import io.cobalt.tv.ui.components.Brand
import io.cobalt.tv.ui.components.ButtonStyle
import io.cobalt.tv.ui.components.CobaltButton
import io.cobalt.tv.ui.components.CobaltSurface
import io.cobalt.tv.ui.components.DevMark
import io.cobalt.tv.ui.theme.Cobalt
import io.cobalt.tv.ui.theme.LocalLayout
import androidx.compose.foundation.lazy.LazyColumn
import io.cobalt.tv.ui.theme.screenPadding

/** The portals set up on this TV, as cards; and one to add another. */
@Composable
fun ProfilesScreen(vm: AppViewModel, profiles: List<Profile>) {
    val first = remember { FocusRequester() }
    var confirmDelete by remember { mutableStateOf<String?>(null) }

    val layout = LocalLayout.current
    Column(Modifier.fillMaxSize().background(Cobalt.Bg).padding(Cobalt.screenPadding)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (layout.compact) {
                // On a phone the version goes under the name, lined up with it
                // (past the 28 dp logo and its 10 dp gap), so the row fits.
                Column(Modifier.weight(1f)) {
                    Brand()
                    Text(BuildConfig.VERSION_NAME, style = Cobalt.Small.copy(fontFamily = FontFamily.Monospace, color = Cobalt.Faint), modifier = Modifier.padding(start = 38.dp))
                }
            } else {
                Brand()
                Spacer(Modifier.weight(1f))
            }
            if (!layout.compact) {
                Text(BuildConfig.VERSION_NAME, style = Cobalt.Small.copy(fontFamily = FontFamily.Monospace, color = Cobalt.Faint))
                Spacer(Modifier.width(12.dp))
            }
            DevMark()
            Spacer(Modifier.width(16.dp))
            CobaltButton("Settings", onClick = vm::openSettings, style = ButtonStyle.Ghost, compact = layout.compact)
        }
        Spacer(Modifier.height(if (layout.compact) 12.dp else 36.dp))
        Text(if (profiles.isEmpty()) "Set up your first portal" else "Choose a portal", style = Cobalt.H1)
        Text(
            if (profiles.isEmpty()) {
                "You need the portal address your provider gave you and the MAC address they registered for this box."
            } else {
                (if (layout.touch) "Tap a portal to open it." else "OK opens a portal.") + " Each one remembers the channel you watched last."
            },
            style = Cobalt.Lede,
            modifier = Modifier.padding(top = 6.dp, bottom = 26.dp),
        )
        val cards: androidx.compose.foundation.lazy.LazyListScope.() -> Unit = {
            items(profiles, key = { it.id }) { profile ->
                ProfileCard(
                    profile = profile,
                    confirming = confirmDelete == profile.id,
                    modifier = if (profile == profiles.first()) Modifier.focusRequester(first) else Modifier,
                    onOpen = { vm.connect(profile) },
                    onEdit = { vm.editProfile(profile) },
                    onDelete = { confirmDelete = profile.id },
                    onConfirm = { confirmDelete = null; vm.deleteProfile(profile) },
                    onCancel = { confirmDelete = null },
                )
            }
            item(key = "add") {
                AddCard(
                    modifier = if (profiles.isEmpty()) Modifier.focusRequester(first) else Modifier,
                    onClick = vm::addProfile,
                )
            }
        }
        // Cards in a row for a remote to cross; down the screen for a thumb.
        if (layout.compact) {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(16.dp),
                contentPadding = PaddingValues(vertical = 8.dp),
                content = cards,
            )
        } else {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(22.dp),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 12.dp),
                content = cards,
            )
        }
    }
    LaunchedEffect(profiles.isEmpty()) { if (!layout.touch) runCatching { first.requestFocus() } }
}

private val CardWidth = 250.dp

/** A card's width: fixed in a row, the screen's in a column. */
@Composable
private fun Modifier.cardWidth(): Modifier = if (LocalLayout.current.compact) fillMaxWidth() else width(CardWidth)

@Composable
private fun ProfileCard(
    profile: Profile,
    confirming: Boolean,
    modifier: Modifier,
    onOpen: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    val base = PortalUrl.normalize(profile.portalUrl)
    Column(Modifier.cardWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        CobaltSurface(
            onClick = onOpen,
            modifier = modifier.fillMaxWidth().height(150.dp),
            shape = RoundedCornerShape(12.dp),
            container = Cobalt.Surface,
            focusedScale = 1.07f,
        ) {
            Column(Modifier.fillMaxSize().padding(16.dp)) {
                Text(profile.name, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    base?.substringAfter("://") ?: profile.portalUrl,
                    style = Cobalt.Small,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
                Spacer(Modifier.weight(1f))
                Text(profile.mac, style = Cobalt.Mono.copy(fontSize = 14.sp, color = Cobalt.Muted))
                Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Tag(profile.model)
                    if (base != null && PortalUrl.isCleartext(base)) Tag("Unencrypted", warn = true)
                }
            }
        }
        if (confirming) {
            Text("Remove ${profile.name}?", style = Cobalt.Small.copy(color = Cobalt.Warn))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CobaltButton("Remove", onClick = onConfirm, style = ButtonStyle.Primary)
                CobaltButton("Keep", onClick = onCancel)
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CobaltButton("Edit", onClick = onEdit, style = ButtonStyle.Ghost)
                CobaltButton("Remove", onClick = onDelete, style = ButtonStyle.Ghost)
            }
        }
    }
}

@Composable
private fun AddCard(modifier: Modifier, onClick: () -> Unit) {
    CobaltSurface(
        onClick = onClick,
        modifier = modifier.cardWidth().height(150.dp),
        shape = RoundedCornerShape(12.dp),
        container = Cobalt.Raised.copy(alpha = 0.5f),
        focusedScale = 1.07f,
    ) {
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Text("+", fontSize = 44.sp, color = Cobalt.Accent)
            Text("Add a portal", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
fun Tag(text: String, warn: Boolean = false) {
    Box(
        Modifier
            .background(if (warn) Cobalt.Warn.copy(alpha = 0.14f) else Cobalt.Raised, RoundedCornerShape(10.dp))
            .padding(horizontal = 8.dp, vertical = 2.dp),
    ) {
        Text(text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = if (warn) Cobalt.Warn else Cobalt.Muted, maxLines = 1, softWrap = false)
    }
}

@Composable
fun Dot(modifier: Modifier = Modifier) {
    Box(modifier.size(8.dp).background(Cobalt.AccentBright, RoundedCornerShape(4.dp)))
}
