// Where the page keeps what it remembers for a portal: on the server, so the
// phone, the laptop and the television share it, and so it outlives a
// browser that clears what pages store.
//
// It looks like a Storage (getItem, setItem, removeItem), so the things that
// remember (ResumeBook, Prefs) need not know. A key of the shape
// `cobalt.<name>.<profile id>` belongs to a portal and goes to the server
// once that portal has been attached; any other key is this browser's own.

const SHAPE = /^cobalt\.([a-z0-9][a-z0-9_-]*)\.([A-Za-z0-9_-]+)$/

export class Kept {
  /**
   * `local` is the browser's own Storage. `send(profileId, name, json)`
   * keeps a value on the server, where `json` is JSON text or null to forget
   * it; it returns a promise that rejects if the server did not take it.
   */
  constructor(local, send) {
    this.local = local
    this.send = send
    /** profile id → Map of name → JSON text, for the portals attached. */
    this.held = new Map()
    /** key → JSON text or null: what the server has not taken yet. */
    this.pending = new Map()
    this.busy = false
    this.running = Promise.resolve()
  }

  /**
   * A portal was opened, and `kept` is what the server holds for it (name to
   * value): from now on that is what is read, and writes go there. With
   * `kept` null the server keeps nothing, and the browser's own storage
   * goes on being used.
   */
  attach(profileId, kept) {
    if (!kept) {
      this.held.delete(profileId)
      return
    }
    const names = new Map()
    for (const [name, value] of Object.entries(kept)) names.set(name, JSON.stringify(value))
    // What was written and never reached the server is newer than what it holds.
    for (const [key, json] of this.pending) {
      const m = SHAPE.exec(key)
      if (!m || m[2] !== profileId) continue
      if (json === null) names.delete(m[1])
      else names.set(m[1], json)
    }
    this.held.set(profileId, names)
    this.flush()
  }

  place(key) {
    const m = SHAPE.exec(key)
    return m && this.held.has(m[2]) ? { name: m[1], names: this.held.get(m[2]), profileId: m[2] } : null
  }

  getItem(key) {
    const at = this.place(key)
    if (!at) return this.local.getItem(key)
    return at.names.has(at.name) ? at.names.get(at.name) : null
  }

  setItem(key, value) {
    const at = this.place(key)
    if (!at) return this.local.setItem(key, value)
    at.names.set(at.name, String(value))
    this.pending.set(key, String(value))
    return this.flush()
  }

  removeItem(key) {
    const at = this.place(key)
    if (!at) return this.local.removeItem(key)
    at.names.delete(at.name)
    this.pending.set(key, null)
    return this.flush()
  }

  /**
   * Sends what is waiting, one value at a time, the latest of each. What the
   * server does not take waits for the next write, or the next attach.
   * Resolves when there is nothing left to try.
   */
  flush() {
    // A run under way picks up whatever is written while it is sending.
    if (!this.busy) this.running = this.drain()
    return this.running
  }

  async drain() {
    this.busy = true
    try {
      const failed = new Set()
      for (;;) {
        const next = [...this.pending.keys()].find((k) => !failed.has(k) && this.place(k))
        if (next === undefined) return
        const json = this.pending.get(next)
        const at = this.place(next)
        try {
          await this.send(at.profileId, at.name, json)
          // Unless it was written again meanwhile, it is no longer waiting.
          if (this.pending.get(next) === json) this.pending.delete(next)
        } catch {
          failed.add(next)
        }
      }
    } finally {
      this.busy = false
    }
  }
}
