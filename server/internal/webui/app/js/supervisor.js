// Keeping something playing: when to try again, and when to give up.
//
// The rules are the Android app's:
//  - every start, and every retry, asks the portal for a fresh link: links
//    are short-lived and often good for one connection;
//  - a failure is retried up to three times, after 1, 2 and 4 seconds, unless
//    it is one that trying again cannot mend;
//  - once the picture is moving the count starts again from nothing;
//  - a live stream that ends has dropped, and is retried; a film that ends
//    has ended.

/** Failures that trying again cannot mend. */
const LASTING = new Set([
  'PORTAL_MAC_NOT_REGISTERED', 'PORTAL_ACCOUNT_EXPIRED', 'PORTAL_TOO_MANY_CONNECTIONS', 'PORTAL_DEVICE_MISMATCH',
  'PASSWORD_REQUIRED', 'NO_SUCH_PROFILE', 'BAD_REQUEST', 'UNPLAYABLE',
])

export class RetryPolicy {
  constructor(maxRetries = 3, baseDelayMs = 1000) {
    this.maxRetries = maxRetries
    this.baseDelayMs = baseDelayMs
  }

  /** Whether an ApiError is worth trying again after. */
  transient(error) {
    return !LASTING.has(error && error.code)
  }

  /** How long to wait before retry number `attempt` (1 is the first); null when out of tries. */
  delayFor(attempt) {
    if (attempt < 1 || attempt > this.maxRetries) return null
    return this.baseDelayMs * 2 ** (attempt - 1)
  }
}

export const Phase = Object.freeze({
  IDLE: 'idle', OPENING: 'opening', PLAYING: 'playing', RETRYING: 'retrying', FAILED: 'failed', ENDED: 'ended',
})

/**
 * Supervises one thing being played. It owns no player: it is told what
 * happens and says what to do.
 *
 * What it is given:
 *  - `open()`: asks for a fresh stream; resolves with a ticket, rejects with an ApiError
 *  - `load(ticket)`: starts the player on a ticket
 *  - `unload(ticket)`: stops the player and gives the ticket back
 *  - `live`: whether this is a live stream
 *  - `onState(state)`: told every change, `{ phase, attempt, error }`; `error`
 *    is an ApiError, or `{ player: 'why' }` for the player's own failure
 *  - `policy`, `setTimer`, `clearTimer`: for tests
 *
 * What it is told: `start()`, `playing()`, `dropped(why)`, `ended()`, `stop()`.
 * After `stop()` it does nothing more, whatever was under way.
 */
export class Supervisor {
  constructor({ open, load, unload, live, onState, policy, setTimer, clearTimer }) {
    this.open = open
    this.load = load
    this.unload = unload
    this.live = !!live
    this.onState = onState || (() => {})
    this.policy = policy || new RetryPolicy()
    this.setTimer = setTimer || ((fn, ms) => setTimeout(fn, ms))
    this.clearTimer = clearTimer || ((t) => clearTimeout(t))
    this.state = { phase: Phase.IDLE, attempt: 0, error: null }
    this.retries = 0
    this.ticket = null
    this.timer = null
    this.run = 0
    this.stopped = false
  }

  set(phase, error = null) {
    this.state = { phase, attempt: this.retries, error }
    this.onState(this.state)
  }

  /** Starts, or starts over with a fresh link and a fresh count. */
  start() {
    if (this.stopped) return
    this.retries = 0
    this.begin()
  }

  async begin() {
    const run = ++this.run
    this.cancelTimer()
    this.drop()
    this.set(this.retries ? Phase.RETRYING : Phase.OPENING)
    let ticket
    try {
      ticket = await this.open()
    } catch (error) {
      if (run !== this.run || this.stopped) return
      if (this.policy.transient(error)) this.again(error)
      else this.set(Phase.FAILED, error)
      return
    }
    if (run !== this.run || this.stopped) {
      // Overtaken while the portal was thinking: the link is not wanted.
      this.unload(ticket)
      return
    }
    this.ticket = ticket
    this.load(ticket)
  }

  /** The picture is moving. */
  playing() {
    if (this.stopped || !this.ticket) return
    this.retries = 0
    this.set(Phase.PLAYING)
  }

  /** The player failed, or stalled for good. */
  dropped(why) {
    if (this.stopped || this.state.phase === Phase.FAILED || this.state.phase === Phase.ENDED) return
    this.again({ player: why || 'The stream stopped' })
  }

  /** The stream came to its end. */
  ended() {
    if (this.stopped) return
    if (this.live) return this.dropped('The stream ended')
    this.drop()
    this.set(Phase.ENDED)
  }

  again(error) {
    this.drop()
    const delay = this.policy.delayFor(this.retries + 1)
    if (delay === null) return this.set(Phase.FAILED, error)
    this.retries += 1
    this.run += 1
    this.set(Phase.RETRYING, error)
    this.cancelTimer()
    this.timer = this.setTimer(() => {
      this.timer = null
      if (!this.stopped) this.begin()
    }, delay)
  }

  /** Stops for good. */
  stop() {
    if (this.stopped) return
    this.stopped = true
    this.run += 1
    this.cancelTimer()
    this.drop()
    this.state = { phase: Phase.IDLE, attempt: 0, error: null }
  }

  drop() {
    if (!this.ticket) return
    const ticket = this.ticket
    this.ticket = null
    this.unload(ticket)
  }

  cancelTimer() {
    if (this.timer !== null) this.clearTimer(this.timer)
    this.timer = null
  }
}
