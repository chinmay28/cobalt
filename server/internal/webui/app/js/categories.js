// Categories as a person wants them set out: some pinned to the top, some
// hidden. The rules are the Android app's (browse/CategoryShelf.kt).

const text = (v) => (typeof v === 'string' ? v : '')

/**
 * Which categories are kept at the top, and which are never to be seen. A
 * category is one or the other or neither: pinning one that is hidden shows
 * it again, hiding one that is pinned unpins it. Never changed in place:
 * every change gives a new one.
 */
export class CategoryPrefs {
  /** `pinned` in the order they were pinned; `hidden` in any order. */
  constructor(pinned = [], hidden = []) {
    this.pinned = Object.freeze([...new Set(pinned.filter(text))])
    this.hidden = Object.freeze([...new Set(hidden.filter(text))].filter((id) => !this.pinned.includes(id)))
    Object.freeze(this)
  }

  isPinned(id) { return this.pinned.includes(id) }
  isHidden(id) { return this.hidden.includes(id) }

  withPinned(id, on) {
    if (on && this.isPinned(id)) return this
    if (on) return new CategoryPrefs([...this.pinned, id], this.hidden.filter((h) => h !== id))
    return new CategoryPrefs(this.pinned.filter((p) => p !== id), this.hidden)
  }

  withHidden(id, on) {
    if (on) return new CategoryPrefs(this.pinned.filter((p) => p !== id), [...this.hidden, id])
    return new CategoryPrefs(this.pinned, this.hidden.filter((h) => h !== id))
  }

  /**
   * The pinned `id` one place towards the top (`by` below 0) or the bottom
   * (above 0) of the pinned ones, past the nearest that `present(id)` says
   * is in the list on show: a pin for a category the portal no longer sends
   * keeps its place without being in the way. Unchanged where `id` is not
   * pinned, or has no such neighbour on that side.
   */
  moved(id, by, present = () => true) {
    const from = this.pinned.indexOf(id)
    if (from < 0 || !by) return this
    const step = by < 0 ? -1 : 1
    let to = from + step
    while (to >= 0 && to < this.pinned.length && !present(this.pinned[to])) to += step
    if (to < 0 || to >= this.pinned.length) return this
    const next = [...this.pinned]
    next.splice(from, 1)
    next.splice(to, 0, id)
    return new CategoryPrefs(next, this.hidden)
  }

  /** As it is kept: `{ pinned, hidden }`. */
  toJSON() {
    return { pinned: [...this.pinned], hidden: [...this.hidden].sort() }
  }

  /** What `toJSON` gave; anything else is no pins and nothing hidden. */
  static from(value) {
    if (!value || typeof value !== 'object') return new CategoryPrefs()
    return new CategoryPrefs(Array.isArray(value.pinned) ? value.pinned : [], Array.isArray(value.hidden) ? value.hidden : [])
  }
}

/**
 * `entries` (`{ id, title, count? }`) set out by `prefs`: `{ fixed, pinned,
 * rest, hidden, shown }`. Entries with an id in `fixedIds` stay at the top in
 * the order given, whatever `prefs` says of them. Pinned ones follow in the
 * order they were pinned, then the rest in the portal's order. `shown` is
 * those three, top to bottom. An id in `prefs` that no entry has is left
 * alone: the portal may bring it back.
 */
export function arrange(entries, prefs, fixedIds = []) {
  const fixedSet = new Set(fixedIds)
  const byId = new Map(entries.map((e) => [e.id, e]))
  const fixed = entries.filter((e) => fixedSet.has(e.id))
  const pinned = prefs.pinned.filter((id) => !fixedSet.has(id)).map((id) => byId.get(id)).filter(Boolean)
  const pinnedIds = new Set(pinned.map((e) => e.id))
  const others = entries.filter((e) => !fixedSet.has(e.id) && !pinnedIds.has(e.id))
  const rest = others.filter((e) => !prefs.isHidden(e.id))
  const hidden = others.filter((e) => prefs.isHidden(e.id))
  return { fixed, pinned, rest, hidden, shown: [...fixed, ...pinned, ...rest] }
}

/**
 * Only the categories of a shelf whose title has every word of `words`,
 * whatever the case; the whole shelf for nothing typed.
 */
export function matching(shelf, words) {
  const wanted = words.trim().toLowerCase().split(/\s+/).filter(Boolean)
  if (!wanted.length) return shelf
  const pick = (list) => list.filter((e) => wanted.every((w) => e.title.toLowerCase().includes(w)))
  const fixed = pick(shelf.fixed)
  const pinned = pick(shelf.pinned)
  const rest = pick(shelf.rest)
  return { fixed, pinned, rest, hidden: pick(shelf.hidden), shown: [...fixed, ...pinned, ...rest] }
}

/** How many channels each genre holds: genre id to count. */
export function counts(channels) {
  const out = new Map()
  for (const c of channels) out.set(c.genreId, (out.get(c.genreId) || 0) + 1)
  return out
}
