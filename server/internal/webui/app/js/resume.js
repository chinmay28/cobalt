// Where films and episodes were left, so they start there next time.

/** What leaving a film at some point means for where it starts next time. */
export const Left = Object.freeze({
  /** Hardly begun: whatever was kept before stands. */
  BARELY_STARTED: 'barelyStarted',
  /** Part-way: next time starts here. */
  PART_WAY: 'partWay',
  /** At the end, or in the credits: next time starts from the top. */
  FINISHED: 'finished',
})

export const START_MS = 10_000
export const END_MS = 60_000

/**
 * Under START_MS in is BARELY_STARTED. Within a minute of the end, or in the
 * last thirtieth of something long, is FINISHED. A length of 0 or less is a
 * length not known, which never finishes.
 */
export function leftAt(positionMs, lengthMs) {
  if (lengthMs > 0 && lengthMs - positionMs < Math.max(END_MS, lengthMs / 30)) return Left.FINISHED
  return positionMs > START_MS ? Left.PART_WAY : Left.BARELY_STARTED
}

/**
 * The films and episodes left part-way on each portal, newest first, kept in
 * the browser so they are still there when the page is opened again.
 *
 * - A title appears once; leaving it again moves it to the front.
 * - Leaving it at its end takes it out.
 * - At most `max` are kept for a portal; the oldest falls off.
 * - What cannot be read back (another version's, or damaged) counts as nothing kept.
 *
 * `storage` is anything with a Storage's getItem, setItem and removeItem.
 * An entry is `{ item, positionMs, lengthMs, under, at }`.
 */
export class ResumeBook {
  constructor(storage, max = 30) {
    this.storage = storage
    this.max = max
    this.listeners = new Set()
  }

  /** Has `listener()` called after anything kept changes. Returns what stops it. */
  subscribe(listener) {
    this.listeners.add(listener)
    return () => this.listeners.delete(listener)
  }

  key(profileId) {
    return `cobalt.resume.${profileId}`
  }

  /** What was left part-way on `profileId`, the one left last first. */
  entries(profileId) {
    try {
      const list = JSON.parse(this.storage.getItem(this.key(profileId)) || '[]')
      if (!Array.isArray(list)) return []
      return list.filter((e) => e && e.item && typeof e.item.id === 'string' && e.positionMs >= 0).slice(0, this.max)
    } catch {
      return []
    }
  }

  /** Where `itemId` was left, in milliseconds, or null if it was not, or was finished. */
  position(profileId, itemId) {
    const entry = this.entries(profileId).find((e) => e.item.id === itemId)
    return entry ? entry.positionMs : null
  }

  /**
   * `item` was left at `positionMs` of `lengthMs`. `under` is what it was
   * opened from; left empty, what was kept for the title before stands.
   * Returns what is now kept for it: null if it was finished, or never got going.
   */
  left(profileId, item, positionMs, lengthMs, under = '', now = Date.now()) {
    const all = this.entries(profileId)
    const before = all.find((e) => e.item.id === item.id) || null
    const others = all.filter((e) => e.item.id !== item.id)
    switch (leftAt(positionMs, lengthMs)) {
      case Left.BARELY_STARTED:
        return before
      case Left.FINISHED:
        this.write(profileId, others)
        return null
      default: {
        const entry = { item, positionMs, lengthMs, under: under || (before ? before.under : ''), at: now }
        this.write(profileId, [entry, ...others].slice(0, this.max))
        return entry
      }
    }
  }

  /** Forgets one title. */
  remove(profileId, itemId) {
    this.write(profileId, this.entries(profileId).filter((e) => e.item.id !== itemId))
  }

  /** Forgets everything kept for a portal: it goes with the portal. */
  clear(profileId) {
    try {
      this.storage.removeItem(this.key(profileId))
    } catch {
      // Refused: there was nothing kept to forget.
    }
    this.changed()
  }

  changed() {
    for (const listener of [...this.listeners]) listener()
  }

  write(profileId, list) {
    try {
      this.storage.setItem(this.key(profileId), JSON.stringify(list))
    } catch {
      // Storage full or refused (a private window): nothing is kept, and
      // nothing else should fail for it.
    }
    this.changed()
  }
}
