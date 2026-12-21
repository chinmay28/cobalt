// Holding: a long press of a finger, a held OK on a remote, a right click of
// a mouse. All three mean the same here, as they do in the Android app: pin
// a category, make a channel a favourite, save a film.
//
// An element is held if it, or something around it, has `data-hold`. What
// holding it does is the function in its `onholdpress` property.

export const HOLD_MS = 550
/** A finger that moves this far was scrolling, not holding. */
const SLOP_PX = 10

const holder = (target) => (target && target.closest ? target.closest('[data-hold]') : null)

function fire(el) {
  if (el && typeof el.onholdpress === 'function' && el.isConnected) {
    el.onholdpress()
    return true
  }
  return false
}

/**
 * Listens on `doc` for holds by finger and mouse. Returns what stops it.
 * A hold that fired swallows the click that the finger's lifting would make.
 */
export function watchHolds(doc = document) {
  let timer = null
  let pressed = null
  let swallow = false
  const cancel = () => {
    clearTimeout(timer)
    timer = null
    pressed = null
  }
  const down = (event) => {
    cancel()
    swallow = false
    if (event.button) return
    const el = holder(event.target)
    if (!el) return
    pressed = { el, x: event.clientX, y: event.clientY }
    timer = setTimeout(() => {
      const held = pressed
      cancel()
      if (held && fire(held.el)) swallow = true
    }, HOLD_MS)
  }
  const moved = (event) => {
    if (pressed && Math.hypot(event.clientX - pressed.x, event.clientY - pressed.y) > SLOP_PX) cancel()
  }
  const click = (event) => {
    if (!swallow) return
    swallow = false
    event.preventDefault()
    event.stopPropagation()
  }
  const menu = (event) => {
    const el = holder(event.target)
    if (!el) return
    // A long press brings this up on Android, a right click on a desktop.
    event.preventDefault()
    if (pressed || timer) return
    if (!swallow) fire(el)
  }
  doc.addEventListener('pointerdown', down, true)
  doc.addEventListener('pointermove', moved, true)
  doc.addEventListener('pointerup', cancel, true)
  doc.addEventListener('pointercancel', cancel, true)
  doc.addEventListener('scroll', cancel, true)
  doc.addEventListener('click', click, true)
  doc.addEventListener('contextmenu', menu, true)
  return () => {
    cancel()
    doc.removeEventListener('pointerdown', down, true)
    doc.removeEventListener('pointermove', moved, true)
    doc.removeEventListener('pointerup', cancel, true)
    doc.removeEventListener('pointercancel', cancel, true)
    doc.removeEventListener('scroll', cancel, true)
    doc.removeEventListener('click', click, true)
    doc.removeEventListener('contextmenu', menu, true)
  }
}

/**
 * A key that can be pressed or held: `down(key, { tap, hold })` on its
 * keydown (repeats are ignored), `up(key)` on its keyup. `tap()` is called
 * on a release before HOLD_MS, `hold()` once HOLD_MS has passed with the key
 * still down. `setTimer` and `clearTimer` are for tests.
 */
export class KeyHold {
  constructor({ setTimer = (fn, ms) => setTimeout(fn, ms), clearTimer = (t) => clearTimeout(t) } = {}) {
    this.setTimer = setTimer
    this.clearTimer = clearTimer
    this.held = null
  }

  down(key, { tap, hold }) {
    if (this.held && this.held.key === key) return
    this.cancel()
    const held = { key, tap, fired: false, timer: null }
    held.timer = this.setTimer(() => {
      held.fired = true
      hold()
    }, HOLD_MS)
    this.held = held
  }

  up(key) {
    const held = this.held
    if (!held || held.key !== key) return
    this.held = null
    this.clearTimer(held.timer)
    if (!held.fired) held.tap()
  }

  /** Forgets a key that is down: neither a tap nor a hold comes of it. */
  cancel() {
    if (this.held) this.clearTimer(this.held.timer)
    this.held = null
  }
}
