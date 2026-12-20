package io.cobalt.tv.ui.components

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import io.cobalt.tv.ui.theme.Cobalt
import io.cobalt.tv.ui.theme.LocalLayout

/**
 * A text field for a remote. The D-pad moves past it like a button, without
 * the keyboard springing up at every step; OK opens the TV's keyboard, and
 * Done (or moving away) puts focus back on the field.
 *
 * On a touch screen it is an ordinary text box: a tap anywhere on it opens
 * the keyboard, and Done closes it.
 */
@Composable
fun TvTextField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    error: String? = null,
    note: String? = null,
    keyboardType: KeyboardType = KeyboardType.Text,
    monospace: Boolean = false,
    /** A password: shown as dots. */
    secret: Boolean = false,
    outerRequester: FocusRequester = remember { FocusRequester() },
    /** The keyboard's Done, after the keyboard has gone: a form of one field sends itself. */
    onDone: (() -> Unit)? = null,
) {
    var editing by remember { mutableStateOf(false) }
    var wasEditing by remember { mutableStateOf(false) }
    val field = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val touch = LocalLayout.current.touch

    LaunchedEffect(editing) {
        if (editing) {
            wasEditing = true
            runCatching { field.requestFocus() }
            keyboard?.show()
        } else if (wasEditing) {
            wasEditing = false
            keyboard?.hide()
            runCatching { outerRequester.requestFocus() }
        }
    }

    Column(modifier) {
        Text(label, style = Cobalt.Small, modifier = Modifier.padding(start = 2.dp, bottom = 4.dp))
        CobaltSurface(
            onClick = {
                if (touch) {
                    runCatching { field.requestFocus() }
                    keyboard?.show()
                } else {
                    editing = true
                }
            },
            modifier = Modifier.fillMaxWidth().focusRequester(outerRequester),
            container = Cobalt.Surface,
            border = if (error != null) Cobalt.Error else Cobalt.Border,
            focusedScale = 1.02f,
        ) {
            Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    singleLine = true,
                    textStyle = TextStyle(
                        color = Cobalt.Text,
                        fontSize = 17.sp,
                        fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default,
                    ),
                    cursorBrush = SolidColor(Cobalt.AccentBright),
                    visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
                    keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else keyboardType, imeAction = ImeAction.Done, autoCorrectEnabled = false),
                    keyboardActions = KeyboardActions(onDone = {
                        if (touch) focus.clearFocus() else editing = false
                        onDone?.invoke()
                    }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(field)
                        // A remote reaches the text only through OK; a finger, directly.
                        .focusProperties { canFocus = touch || editing }
                        .onFocusChanged { if (!it.isFocused && editing) editing = false },
                )
                if (value.isEmpty()) Text(placeholder, color = Cobalt.Faint, fontSize = 17.sp)
            }
        }
        when {
            error != null -> Text(error, color = Cobalt.Error, fontSize = 13.sp, modifier = Modifier.padding(start = 2.dp, top = 3.dp))
            note != null -> Text(note, style = Cobalt.Small, modifier = Modifier.padding(start = 2.dp, top = 3.dp))
        }
    }
}
