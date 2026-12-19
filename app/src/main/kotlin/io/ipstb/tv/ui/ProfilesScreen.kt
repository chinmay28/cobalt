package io.ipstb.tv.ui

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
import io.ipstb.profiles.Profile
import io.ipstb.stalker.PortalUrl
import io.ipstb.tv.AppViewModel
import io.ipstb.tv.BuildConfig
import io.ipstb.tv.ui.components.Brand
import io.ipstb.tv.ui.components.ButtonStyle
import io.ipstb.tv.ui.components.SandButton
import io.ipstb.tv.ui.components.SandSurface
import io.ipstb.tv.ui.theme.Sand

/** The portals set up on this TV, as cards; and one to add another. */
@Composable
fun ProfilesScreen(vm: AppViewModel, profiles: List<Profile>) {
    val first = remember { FocusRequester() }
    var confirmDelete by remember { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxSize().background(Sand.Bg).padding(Sand.ScreenPadding)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Brand()
            Spacer(Modifier.weight(1f))
            Text("v${BuildConfig.VERSION_NAME}", style = Sand.Small.copy(fontFamily = FontFamily.Monospace, color = Sand.Faint))
            Spacer(Modifier.width(16.dp))
            SandButton("Settings", onClick = vm::openSettings, style = ButtonStyle.Ghost)
        }
        Spacer(Modifier.height(36.dp))
        Text(if (profiles.isEmpty()) "Set up your first portal" else "Choose a portal", style = Sand.H1)
        Text(
            if (profiles.isEmpty()) {
                "You need the portal address your provider gave you and the MAC address they registered for this box."
            } else {
                "OK opens a portal. Each one remembers the channel you watched last."
            },
            style = Sand.Lede,
            modifier = Modifier.padding(top = 6.dp, bottom = 26.dp),
        )
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(22.dp),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 12.dp),
        ) {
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
    }
    LaunchedEffect(profiles.isEmpty()) { runCatching { first.requestFocus() } }
}

private val CardWidth = 250.dp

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
    Column(Modifier.width(CardWidth), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SandSurface(
            onClick = onOpen,
            modifier = modifier.fillMaxWidth().height(150.dp),
            shape = RoundedCornerShape(12.dp),
            container = Sand.Surface,
            focusedScale = 1.07f,
        ) {
            Column(Modifier.fillMaxSize().padding(16.dp)) {
                Text(profile.name, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    base?.substringAfter("://") ?: profile.portalUrl,
                    style = Sand.Small,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
                Spacer(Modifier.weight(1f))
                Text(profile.mac, style = Sand.Mono.copy(fontSize = 14.sp, color = Sand.Muted))
                Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Tag(profile.model)
                    if (base != null && PortalUrl.isCleartext(base)) Tag("Unencrypted", warn = true)
                }
            }
        }
        if (confirming) {
            Text("Remove ${profile.name}?", style = Sand.Small.copy(color = Sand.Warn))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SandButton("Remove", onClick = onConfirm, style = ButtonStyle.Primary)
                SandButton("Keep", onClick = onCancel)
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SandButton("Edit", onClick = onEdit, style = ButtonStyle.Ghost)
                SandButton("Remove", onClick = onDelete, style = ButtonStyle.Ghost)
            }
        }
    }
}

@Composable
private fun AddCard(modifier: Modifier, onClick: () -> Unit) {
    SandSurface(
        onClick = onClick,
        modifier = modifier.width(CardWidth).height(150.dp),
        shape = RoundedCornerShape(12.dp),
        container = Sand.Raised.copy(alpha = 0.5f),
        focusedScale = 1.07f,
    ) {
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Text("+", fontSize = 44.sp, color = Sand.Accent)
            Text("Add a portal", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
fun Tag(text: String, warn: Boolean = false) {
    Box(
        Modifier
            .background(if (warn) Sand.Warn.copy(alpha = 0.14f) else Sand.Raised, RoundedCornerShape(10.dp))
            .padding(horizontal = 8.dp, vertical = 2.dp),
    ) {
        Text(text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = if (warn) Sand.Warn else Sand.Muted)
    }
}

@Composable
fun Dot(modifier: Modifier = Modifier) {
    Box(modifier.size(8.dp).background(Sand.AccentBright, RoundedCornerShape(4.dp)))
}
