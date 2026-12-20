package io.cobalt.tv

import android.view.KeyEvent

/**
 * The buttons of a Fire TV remote (and of other Android TV remotes and
 * keyboards), as what they mean here. Several keys can mean one thing: Select
 * on the remote, Enter on a keyboard.
 *
 * The Fire TV Alexa Voice Remote has the D-pad and Select, Back, Home, ≡ Menu,
 * ◀◀ Rewind, ▶❚❚ Play/Pause, ▶▶ Fast-forward; newer ones add channel ▲▼, a
 * Guide button and a Live button; Fire TV Edition TVs' remotes add digits.
 * Home is the system's and never reaches the app.
 */
enum class RemoteAction {
    UP, DOWN, LEFT, RIGHT, SELECT,
    MENU,
    PLAY_PAUSE, PLAY, PAUSE, REWIND, FAST_FORWARD,
    CHANNEL_UP, CHANNEL_DOWN, LAST_CHANNEL,
    GUIDE, LIVE, INFO,
    DIGIT;

    companion object {
        /** What [keyCode] means, or null for a key the app leaves alone (Back, Home, volume…). */
        fun of(keyCode: Int): RemoteAction? = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> UP
            KeyEvent.KEYCODE_DPAD_DOWN -> DOWN
            KeyEvent.KEYCODE_DPAD_LEFT -> LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> RIGHT
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A -> SELECT
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_SETTINGS -> MENU
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.KEYCODE_SPACE -> PLAY_PAUSE
            KeyEvent.KEYCODE_MEDIA_PLAY -> PLAY
            KeyEvent.KEYCODE_MEDIA_PAUSE -> PAUSE
            KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD, KeyEvent.KEYCODE_MEDIA_STEP_BACKWARD -> REWIND
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD, KeyEvent.KEYCODE_MEDIA_STEP_FORWARD -> FAST_FORWARD
            KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_MEDIA_NEXT -> CHANNEL_UP
            KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> CHANNEL_DOWN
            KeyEvent.KEYCODE_LAST_CHANNEL -> LAST_CHANNEL
            KeyEvent.KEYCODE_GUIDE, KeyEvent.KEYCODE_TV_CONTENTS_MENU -> GUIDE
            KeyEvent.KEYCODE_TV, KeyEvent.KEYCODE_TV_INPUT -> LIVE
            KeyEvent.KEYCODE_INFO, KeyEvent.KEYCODE_TV_DATA_SERVICE -> INFO
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9, in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> DIGIT
            else -> null
        }

        /** The digit a [DIGIT] key stands for. */
        fun digitOf(keyCode: Int): Int? = when (keyCode) {
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> keyCode - KeyEvent.KEYCODE_0
            in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> keyCode - KeyEvent.KEYCODE_NUMPAD_0
            else -> null
        }
    }
}
