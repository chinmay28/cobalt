// The keys of a remote, a keyboard or a game pad's arrows, as what they mean
// here. Several keys can mean one thing: OK on a remote, Enter on a keyboard.
//
// A TV remote reaches a browser as a keyboard: over HDMI-CEC, or as a USB or
// Bluetooth remote that types arrows and Enter. What its other buttons send
// varies, so each meaning takes every key that is known to carry it.

export const Action = Object.freeze({
  UP: 'up', DOWN: 'down', LEFT: 'left', RIGHT: 'right', SELECT: 'select', BACK: 'back',
  MENU: 'menu', PLAY_PAUSE: 'playPause', PLAY: 'play', PAUSE: 'pause',
  REWIND: 'rewind', FAST_FORWARD: 'fastForward',
  CHANNEL_UP: 'channelUp', CHANNEL_DOWN: 'channelDown', LAST_CHANNEL: 'lastChannel',
  GUIDE: 'guide', INFO: 'info', DIGIT: 'digit',
})

const BY_KEY = {
  ArrowUp: Action.UP, ArrowDown: Action.DOWN, ArrowLeft: Action.LEFT, ArrowRight: Action.RIGHT,
  Enter: Action.SELECT, Select: Action.SELECT, Accept: Action.SELECT,
  Escape: Action.BACK, Backspace: Action.BACK, BrowserBack: Action.BACK, GoBack: Action.BACK,
  ContextMenu: Action.MENU, Settings: Action.MENU,
  MediaPlayPause: Action.PLAY_PAUSE, ' ': Action.PLAY_PAUSE,
  MediaPlay: Action.PLAY, Play: Action.PLAY, MediaPause: Action.PAUSE, Pause: Action.PAUSE,
  MediaRewind: Action.REWIND, MediaFastForward: Action.FAST_FORWARD,
  ChannelUp: Action.CHANNEL_UP, PageUp: Action.CHANNEL_UP, MediaTrackNext: Action.CHANNEL_UP,
  ChannelDown: Action.CHANNEL_DOWN, PageDown: Action.CHANNEL_DOWN, MediaTrackPrevious: Action.CHANNEL_DOWN,
  MediaLast: Action.LAST_CHANNEL,
  Guide: Action.GUIDE, Info: Action.INFO,
}

// Old engines, and some remotes, say only a number.
const BY_CODE = {
  37: Action.LEFT, 38: Action.UP, 39: Action.RIGHT, 40: Action.DOWN,
  13: Action.SELECT, 27: Action.BACK, 8: Action.BACK,
  33: Action.CHANNEL_UP, 34: Action.CHANNEL_DOWN,
  179: Action.PLAY_PAUSE, 227: Action.REWIND, 228: Action.FAST_FORWARD,
}

// Letters a keyboard has and a remote does not, for the buttons a remote has
// and a keyboard does not.
const BY_LETTER = { m: Action.MENU, g: Action.GUIDE, i: Action.INFO, l: Action.LAST_CHANNEL }

/**
 * What a key press means: `{ action }`, with `digit` for a number key, or
 * null for a key the app leaves alone. Takes anything with a KeyboardEvent's
 * `key` and `keyCode`.
 *
 * With Ctrl, Alt or Meta held the key is the browser's, not the app's.
 */
export function actionOf(event) {
  if (event.ctrlKey || event.altKey || event.metaKey) return null
  const key = event.key && event.key !== 'Unidentified' ? event.key : undefined
  if (key !== undefined) {
    if (key.length === 1 && key >= '0' && key <= '9') return { action: Action.DIGIT, digit: Number(key) }
    if (BY_KEY[key]) return { action: BY_KEY[key] }
    if (key.length === 1 && BY_LETTER[key.toLowerCase()]) return { action: BY_LETTER[key.toLowerCase()] }
    return null
  }
  const code = event.keyCode
  if (code >= 48 && code <= 57) return { action: Action.DIGIT, digit: code - 48 }
  if (code >= 96 && code <= 105) return { action: Action.DIGIT, digit: code - 96 }
  return BY_CODE[code] ? { action: BY_CODE[code] } : null
}

/**
 * Whether a key pressed in a text field is the field's own business rather
 * than the app's. Everything is, but for Up and Down, which are how a remote
 * leaves a field, and Escape, which goes back. (Backspace goes back anywhere
 * else; in a field it rubs out. Enter submits the field's form.)
 */
export function fieldKeeps(event, action) {
  if (action === Action.UP || action === Action.DOWN) return false
  return !(action === Action.BACK && event.key === 'Escape')
}
