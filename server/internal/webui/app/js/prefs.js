// What this browser remembers between visits, beyond where films were left:
// which portal was open, which channel was on, which were on lately.
//
// It is this browser's own: another screen on the same server keeps its own.
// The portals themselves live on the server, so every screen sees those.

const RECENT_MAX = 12

export class Prefs {
  /** `storage` is anything with a Storage's getItem, setItem and removeItem. */
  constructor(storage) {
    this.storage = storage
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

  /** Forgets everything kept for a portal: it goes with the portal. */
  forget(profileId) {
    this.write(`cobalt.recent.${profileId}`, null)
    if (this.profile === profileId) this.profile = null
  }
}
