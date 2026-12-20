package io.cobalt.tv.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type

/**
 * Tells a press of OK made here from the tail of one made somewhere else.
 *
 * What a held OK opens (a question over the screen, another view of it)
 * appears with the key still down, and puts focus on something of its own.
 * The repeats and the release of that press are not a press of whatever now
 * has focus: until OK has gone down afresh here, they are to be dropped.
 */
class PressGate {
    private var pressedHere = false

    /** OK went down, or is repeating ([repeatCount] above 0) while held; true if it is to be dropped. */
    fun dropDown(repeatCount: Int): Boolean {
        if (repeatCount == 0) pressedHere = true
        return !pressedHere
    }

    /** OK came up; true if it is to be dropped. */
    fun dropUp(): Boolean = !pressedHere
}

/**
 * Drops what is left of an OK that was pressed before this was on the
 * screen: see [PressGate]. Other keys pass.
 */
@Composable
fun Modifier.freshPresses(): Modifier {
    val gate = remember { PressGate() }
    return onPreviewKeyEvent { e ->
        if (e.key != Key.DirectionCenter && e.key != Key.Enter && e.key != Key.NumPadEnter) return@onPreviewKeyEvent false
        when (e.type) {
            KeyEventType.KeyDown -> gate.dropDown(e.nativeKeyEvent.repeatCount)
            KeyEventType.KeyUp -> gate.dropUp()
            else -> false
        }
    }
}
