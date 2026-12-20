package io.cobalt.tv.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.cobalt.tv.ui.theme.Cobalt
import io.cobalt.tv.ui.theme.LocalLayout

/**
 * A panel over whatever screen is showing, dimmed behind it: a question to
 * answer before going on. Drawn in the app's own window rather than a dialog's,
 * so the remote's focus is held inside it here: the D-pad cannot wander to the
 * screen underneath, a finger cannot reach it, and Back answers no.
 *
 * It usually opens on a held OK, with the key still down. The release of that
 * press is not a press of whatever the panel put focus on, and is dropped.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun Overlay(onDismiss: () -> Unit, maxWidth: Dp = 580.dp, content: @Composable ColumnScope.() -> Unit) {
    BackHandler(onBack = onDismiss)
    var pressedHere by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(16.dp)
    val compact = LocalLayout.current.compact
    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0xC0000000))
            .pointerInput(Unit) { detectTapGestures { } }
            .onPreviewKeyEvent { e ->
                if (e.key != Key.DirectionCenter && e.key != Key.Enter && e.key != Key.NumPadEnter) return@onPreviewKeyEvent false
                when (e.type) {
                    KeyEventType.KeyDown -> {
                        // A repeat of the press that opened the panel is still that press.
                        if (e.nativeKeyEvent.repeatCount == 0) pressedHere = true
                        !pressedHere
                    }
                    KeyEventType.KeyUp -> !pressedHere
                    else -> false
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .padding(if (compact) 14.dp else 32.dp)
                .widthIn(max = maxWidth)
                .fillMaxWidth()
                .clip(shape)
                .background(Cobalt.Surface)
                .border(1.dp, Cobalt.Border, shape)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = if (compact) 18.dp else 28.dp, vertical = if (compact) 18.dp else 24.dp)
                .focusProperties { exit = { FocusRequester.Cancel } }
                .focusGroup(),
            content = content,
        )
    }
}
