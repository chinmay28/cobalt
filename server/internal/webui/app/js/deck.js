// What is playing, wherever the screens go.
//
// One thing plays at a time, on one <video> that is never thrown away (an
// iPhone lets a page start sound only on an element a finger has started
// before). It is either full: the whole screen, taking the remote; or small:
// a picture beside the channel list on a television, a strip above the bar
// on a phone, while the screens underneath are used as usual.
//
// Going full is a step in the browser's history, so that Back, the phone's
// or the remote's, leaves it. Leaving a channel makes it small and it plays
// on; leaving anything else stops it.

/** Whether leaving the full screen keeps `play` going: only a channel on now. */
export const staysOn = (play) => !!play && !!play.channel && !play.catchup

export class Deck {
  /**
   * `history` is the browser's (pushState, back); `depth()` is how many
   * screens are open.
   */
  constructor({ history, depth }) {
    this.history = history
    this.depth = depth
    /** What is playing: `{ key, play, channels, queue, under, shown, shownComplete }`, or null. */
    this.current = null
    this.full = false
    /** With the deck full: how many screens are under it. Any more are on top of it. */
    this.above = 0
    /** What the player says of itself: `{ phase, blocked }`. */
    this.status = { phase: 'idle', blocked: false }
    this.serial = 0
    this.listeners = new Set()
  }

  /** Calls `listener()` after any change. Returns what stops it. */
  subscribe(listener) {
    this.listeners.add(listener)
    return () => this.listeners.delete(listener)
  }

  changed() {
    for (const listener of [...this.listeners]) listener()
  }

  /**
   * Puts something on: `what` is `{ play, channels, queue, under, shown,
   * shownComplete }`, where `play` is `{ channel }`, `{ item }` or
   * `{ catchup, channel }`. Full screen unless `full` is false. What was
   * playing stops.
   */
  play(what, { full = true } = {}) {
    this.current = { channels: [], queue: [], under: '', shown: [], shownComplete: false, ...what, key: ++this.serial }
    this.status = { phase: 'opening', blocked: false }
    if (full) this.enter()
    this.changed()
  }

  /** Something else in the same sitting: the next channel, the next episode. */
  retune(play) {
    if (!this.current) return
    this.current = { ...this.current, play }
    this.changed()
  }

  /** Whether `play` is what is on. */
  isOn(play) {
    const now = this.current && this.current.play
    if (!now || !play) return false
    if (play.catchup || now.catchup) return !!play.catchup && !!now.catchup && play.catchup.id === now.catchup.id
    if (play.channel || now.channel) return !!play.channel && !!now.channel && play.channel.id === now.channel.id
    return !!play.item && !!now.item && play.item.id === now.item.id
  }

  enter() {
    if (this.full) return
    this.full = true
    this.above = this.depth()
    this.history.pushState({ depth: this.above - 1, deck: true }, '')
  }

  /** What is playing small, made full. */
  show() {
    if (!this.current || this.full) return
    this.enter()
    this.changed()
  }

  /** Leaves the full screen, as Back does. */
  back() {
    if (this.full) this.history.back()
  }

  /** Stops what is playing, full or small. */
  stop() {
    if (!this.current) return
    const wasFull = this.full
    this.current = null
    this.full = false
    this.status = { phase: 'idle', blocked: false }
    this.changed()
    // The step that made it full is taken back; `popped` then finds nothing to do.
    if (wasFull) this.history.back()
  }

  /**
   * The browser went back or forward to a step whose state is `state`: the
   * deck is full only if that step says so.
   */
  popped(state) {
    const full = !!(state && state.deck)
    if (!this.current || full === this.full) return
    if (full) {
      // Forward again, to a step where it was full: there is no bringing back what was stopped, but what plays can fill the screen.
      this.full = true
      this.above = this.depth()
    } else {
      this.full = false
      if (!staysOn(this.current.play)) {
        this.current = null
        this.status = { phase: 'idle', blocked: false }
      }
    }
    this.changed()
  }

  /** The player says how it is doing. */
  report(status) {
    if (status.phase === this.status.phase && status.blocked === this.status.blocked) return
    this.status = status
    this.changed()
  }
}
