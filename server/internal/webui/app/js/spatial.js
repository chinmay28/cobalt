// Moving the focus with arrows: from what has it, to the nearest thing in the
// direction pressed.
//
// The choice is geometry and nothing else, so it is a pure function over
// rectangles, tested without a browser.

/** How far, in pixels, two things may overlap and one still count as beyond the other. */
const OVERLAP = 4

/**
 * The index in `candidates` of the best rectangle to move to from `from` in
 * `direction` ('up', 'down', 'left', 'right'), or -1 if nothing lies that way.
 * Rectangles are `{ left, top, right, bottom }`.
 *
 * A candidate counts if it lies beyond `from` in the direction: it starts
 * where `from` ends, or later, give or take a few pixels. Among those, the
 * nearest wins, where distance is the gap along the direction plus three
 * times the gap across it: something straight ahead and far beats something
 * close and off to one side, which is what a person holding a remote expects
 * of a row or a column.
 */
export function nearest(from, candidates, direction) {
  const horizontal = direction === 'left' || direction === 'right'
  const forward = direction === 'right' || direction === 'down'
  // Flip so that every direction reads as "towards larger numbers along a".
  const span = (r) => {
    const [a0, a1, b0, b1] = horizontal ? [r.left, r.right, r.top, r.bottom] : [r.top, r.bottom, r.left, r.right]
    return forward ? { a0, a1, b0, b1 } : { a0: -a1, a1: -a0, b0, b1 }
  }
  const f = span(from)
  let best = -1
  let bestScore = Infinity
  candidates.forEach((candidate, index) => {
    const c = span(candidate)
    const along = c.a0 - f.a1
    if (along < -OVERLAP) return
    const across = Math.max(0, c.b0 - f.b1, f.b0 - c.b1)
    // Of two as near as each other, the one more nearly in line.
    const offCentre = Math.abs((c.b0 + c.b1) / 2 - (f.b0 + f.b1) / 2)
    const score = Math.max(0, along) + across * 3 + offCentre / 1000
    if (score < bestScore) {
      bestScore = score
      best = index
    }
  })
  return best
}

/**
 * `rect` as much of it as shows through `box`: a rectangle scrolled out of a
 * list is, for finding it from outside, at the edge of the list it will
 * scroll in from, not out where its coordinates put it, on top of something
 * else.
 */
export function clip(rect, box) {
  const within = (v, low, high) => Math.min(Math.max(v, low), high)
  return {
    left: within(rect.left, box.left, box.right),
    right: within(rect.right, box.left, box.right),
    top: within(rect.top, box.top, box.bottom),
    bottom: within(rect.bottom, box.top, box.bottom),
  }
}

/**
 * Where each candidate is, as seen from `current`: its rectangle, clipped to
 * every scrolling box it is inside and `current` is not. (Inside the same
 * list nothing is clipped: the row below the last one showing is still below.)
 */
function seenFrom(current, candidates) {
  const scrolls = new Map()
  const scrolling = (el) => {
    if (!scrolls.has(el)) {
      const style = getComputedStyle(el)
      scrolls.set(el, /auto|scroll|hidden/.test(style.overflowX + style.overflowY) ? el.getBoundingClientRect() : null)
    }
    return scrolls.get(el)
  }
  return candidates.map((el) => {
    let rect = el.getBoundingClientRect()
    for (let box = el.parentElement; box && box !== document.body; box = box.parentElement) {
      if (box.contains(current)) break
      const bounds = scrolling(box)
      if (bounds) rect = clip(rect, bounds)
    }
    return rect
  })
}

const FOCUSABLE = '[data-focus]:not([disabled])'

/** The innermost open scope: a dialog holds the focus until it closes. */
function scope(root) {
  const scopes = root.querySelectorAll('[data-focus-scope]')
  return scopes.length ? scopes[scopes.length - 1] : root
}

function visible(el) {
  return el.getClientRects().length > 0
}

/** Everything that can take the focus now, in document order. */
export function focusables(root = document) {
  return [...scope(root).querySelectorAll(FOCUSABLE)].filter(visible)
}

/**
 * What the focus would move to, one step in `direction`: an element, or null
 * if nothing lies that way. With nothing focused (or the focused thing gone,
 * or outside the open dialog) it is what the screen would like focused first.
 *
 * The step is to the nearest thing that way (see `nearest`), but for one
 * rule: into a `data-focus-group` from outside, it is to the group's
 * `aria-current="true"` member, if it has one.
 */
export function next(direction, root = document) {
  const all = focusables(root)
  if (!all.length) return null
  const current = document.activeElement
  if (!current || !all.includes(current)) return preferred(root) || all[0]
  const others = all.filter((el) => el !== current)
  const index = nearest(current.getBoundingClientRect(), seenFrom(current, others), direction)
  if (index < 0) return null
  // Coming into a group from outside it (a list of categories, a row of
  // days), the focus lands on the one that is chosen, not on whichever
  // happens to be level with where it came from.
  const to = others[index]
  const group = to.closest('[data-focus-group]')
  if (group && !group.contains(current)) {
    const chosen = all.find((el) => group.contains(el) && el.getAttribute('aria-current') === 'true')
    if (chosen) return chosen
  }
  return to
}

/** Moves the focus one step in `direction`. Returns the element now focused, or null if nothing moved. */
export function move(direction, root = document) {
  return focus(next(direction, root))
}

/** What a screen, or a part of one, would like focused first: `data-focus="first"`, or failing that its first. */
export function first(root) {
  const inside = [...root.querySelectorAll(FOCUSABLE)].filter(visible)
  return inside.find((el) => el.dataset.focus === 'first') || inside[0] || null
}

function preferred(root) {
  return [...scope(root).querySelectorAll('[data-focus="first"]:not([disabled])')].find(visible)
}

export function focus(el) {
  if (!el) return null
  el.focus({ preventScroll: true })
  el.scrollIntoView({ block: 'nearest', inline: 'nearest' })
  return el
}

/**
 * Puts the focus somewhere sensible if it is nowhere: after a screen changes,
 * what had it may be gone.
 */
export function ensureFocus(root = document) {
  const all = focusables(root)
  if (!all.length || all.includes(document.activeElement)) return
  const to = preferred(root) || all[0]
  // Under a finger, a field that takes the focus unasked throws a keyboard
  // over the screen.
  if (to.tagName === 'INPUT' && matchMedia('(pointer: coarse)').matches) return
  focus(to)
}
