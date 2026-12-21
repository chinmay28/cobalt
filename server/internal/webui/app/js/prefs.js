// What is remembered between visits, beyond where films were left: which
// portal was open, which channels were on lately, which list of channels the
// portal was left on, which categories are pinned and hidden, and how the
// guide and the library were last looked at.
//
// What belongs to a portal is kept under `cobalt.<name>.<profile id>`, which
// the storage it is given (see kept.js) sends to the server, so every screen
// shares it. Which portal was open and how a screen is set out are this
// browser's own: a phone and a television want different things.

import { CategoryPrefs } from './categories.js'

const RECENT_MAX = 20

export class Prefs {
  /** `storage` is anything with a Storage's getItem, setItem and removeItem. */
  constructor(storage) {
    this.storage = storage
    this.listeners = new Set()
  }

  /** Calls `listener()` after categories or a view change. Returns what stops it. */
  subscribe(listener) {
    this.listeners.add(listener)
    return () => this.listeners.delete(listener)
  }

  changed() {
    for (const listener of [...this.listeners]) listener()
  }

  read(key, fallback) {
    try {
      const raw = this.storage.getItem(key)
      return raw === null || raw === undefined ? fallback : JSON.parse(raw)
    } catch {
      return fallback
    }
  }

  write(key, value) {
    try {
      if (value === null || value === undefined) this.storage.removeItem(key)
      else this.storage.setItem(key, JSON.stringify(value))
    } catch {
      // Full, or refused: nothing is remembered, and nothing else fails for it.
    }
  }

  /** The id of the portal that was open last, or null. */
  get profile() {
    const id = this.read('cobalt.profile', null)
    return typeof id === 'string' ? id : null
  }
  set profile(id) {
    this.write('cobalt.profile', id)
  }

  /** The ids of the channels watched lately on a portal, the latest first. */
  recent(profileId) {
    const list = this.read(`cobalt.recent.${profileId}`, [])
    return Array.isArray(list) ? list.filter((id) => typeof id === 'string').slice(0, RECENT_MAX) : []
  }

  /** A channel was put on: it goes to the front. Returns the list as it now is. */
  watched(profileId, channelId) {
    const list = [channelId, ...this.recent(profileId).filter((id) => id !== channelId)].slice(0, RECENT_MAX)
    this.write(`cobalt.recent.${profileId}`, list)
    return list
  }

  /** The channel that was on before the one on now: what "last channel" goes to. */
  previous(profileId, currentId) {
    return this.recent(profileId).find((id) => id !== currentId) || null
  }

  /** The list of channels (a group's id) a portal was left on, or null. */
  lastList(profileId) {
    const id = this.read(`cobalt.list.${profileId}`, null)
    return typeof id === 'string' ? id : null
  }

  setLastList(profileId, groupId) {
    this.write(`cobalt.list.${profileId}`, groupId)
  }

  /**
   * What is pinned and hidden in one list of a portal's categories. `scope`
   * is `itv` for live TV, or a library section's id.
   */
  categories(profileId, scope) {
    return CategoryPrefs.from(this.read(`cobalt.cats-${scope}.${profileId}`, null))
  }

  setCategories(profileId, scope, prefs) {
    const empty = !prefs.pinned.length && !prefs.hidden.length
    this.write(`cobalt.cats-${scope}.${profileId}`, empty ? null : prefs.toJSON())
    this.changed()
  }

  /**
   * How a screen that can be set out two ways was last chosen to be: `guide`
   * is 'grid' or 'day', `library` is 'posters' or 'list'. Null for a choice
   * never made, where the screen picks what suits the device.
   */
  view(name) {
    const value = this.read(`cobalt.view-${name}`, null)
    return typeof value === 'string' ? value : null
  }

  setView(name, value) {
    this.write(`cobalt.view-${name}`, value)
    this.changed()
  }

  /** Forgets what this browser kept for a portal: it goes with the portal. */
  forget(profileId) {
    this.write(`cobalt.recent.${profileId}`, null)
    this.write(`cobalt.list.${profileId}`, null)
    if (this.profile === profileId) this.profile = null
  }
}
