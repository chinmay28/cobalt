import { test } from 'node:test'
import assert from 'node:assert/strict'
import { Supervisor, RetryPolicy, Phase } from '../app/js/supervisor.js'
import { ApiError } from '../app/js/api.js'

/**
 * A supervisor with everything around it in hand: links that are given or
 * refused when the test says, a player that only records, and timers that
 * fire when the test says.
 */
function rig({ live = true } = {}) {
  const r = { states: [], loaded: [], unloaded: [], timers: [], opens: [], next: 1 }
  r.supervisor = new Supervisor({
    live,
    open: () => new Promise((resolve, reject) => r.opens.push({ resolve, reject })),
    load: (ticket) => r.loaded.push(ticket.id),
    unload: (ticket) => r.unloaded.push(ticket.id),
    onState: (state) => r.states.push(state),
    setTimer: (fn, ms) => {
      const timer = { fn, ms, cancelled: false }
      r.timers.push(timer)
      return timer
    },
    clearTimer: (timer) => {
      timer.cancelled = true
    },
  })
  /** The portal answers the oldest question still open with a link. */
  r.give = async () => {
    const id = `t${r.next++}`
    r.opens.shift().resolve({ id, kind: 'mpegts', url: `/stream/${id}/live.ts` })
    await settle()
    return id
  }
  /** The portal refuses it. */
  r.refuse = async (code) => {
    r.opens.shift().reject(new ApiError(code, code))
    await settle()
  }
  /** The timer set last fires. */
  r.tick = async () => {
    const timer = r.timers[r.timers.length - 1]
    assert.equal(timer.cancelled, false, 'the timer was cancelled')
    timer.fn()
    await settle()
  }
  r.phase = () => r.supervisor.state.phase
  r.delays = () => r.timers.map((t) => t.ms)
  return r
}

const settle = () => new Promise((resolve) => setImmediate(resolve))

test('opens a link, loads it, and plays', async () => {
  const r = rig()
  r.supervisor.start()
  assert.equal(r.phase(), Phase.OPENING)
  const id = await r.give()
  assert.deepEqual(r.loaded, [id])
  r.supervisor.playing()
  assert.equal(r.phase(), Phase.PLAYING)
  assert.deepEqual(r.states.map((s) => s.phase), [Phase.OPENING, Phase.PLAYING])
})

test('a drop is retried with a fresh link, after one, two and four seconds, then given up on', async () => {
  const r = rig()
  r.supervisor.start()
  const first = await r.give()
  r.supervisor.dropped('The stream broke off')
  assert.equal(r.phase(), Phase.RETRYING)
  assert.deepEqual(r.unloaded, [first])
  for (let attempt = 1; attempt <= 3; attempt++) {
    assert.equal(r.supervisor.state.attempt, attempt)
    await r.tick()
    const again = await r.give()
    assert.notEqual(again, first, 'every retry asks for a fresh link')
    r.supervisor.dropped('The stream broke off')
  }
  assert.deepEqual(r.delays(), [1000, 2000, 4000])
  assert.equal(r.phase(), Phase.FAILED)
  assert.deepEqual(r.supervisor.state.error, { player: 'The stream broke off' })
  assert.equal(r.opens.length, 0, 'nothing more is asked for')
  assert.deepEqual(r.loaded, r.unloaded, 'every link taken was given back')
})

test('once the picture is moving the count starts again from nothing', async () => {
  const r = rig()
  r.supervisor.start()
  await r.give()
  for (let round = 0; round < 5; round++) {
    r.supervisor.dropped('hiccup')
    await r.tick()
    await r.give()
    r.supervisor.playing()
    assert.equal(r.phase(), Phase.PLAYING)
  }
  assert.deepEqual(r.delays(), [1000, 1000, 1000, 1000, 1000])
})

test('a refusal that trying again might mend is retried', async () => {
  const r = rig()
  r.supervisor.start()
  await r.refuse('PORTAL_NETWORK')
  assert.equal(r.phase(), Phase.RETRYING)
  assert.equal(r.supervisor.state.error.code, 'PORTAL_NETWORK')
  await r.tick()
  await r.refuse('PORTAL_NO_STREAM')
  await r.tick()
  await r.refuse('STREAM_REFUSED')
  await r.tick()
  await r.refuse('PORTAL_HTTP')
  assert.equal(r.phase(), Phase.FAILED)
  assert.equal(r.supervisor.state.error.code, 'PORTAL_HTTP')
  assert.deepEqual(r.delays(), [1000, 2000, 4000])
})

test('a refusal that trying again cannot mend is not retried', async () => {
  for (const code of ['PORTAL_MAC_NOT_REGISTERED', 'PORTAL_ACCOUNT_EXPIRED', 'PORTAL_TOO_MANY_CONNECTIONS', 'PORTAL_DEVICE_MISMATCH', 'PASSWORD_REQUIRED', 'NO_SUCH_PROFILE']) {
    const r = rig()
    r.supervisor.start()
    await r.refuse(code)
    assert.equal(r.phase(), Phase.FAILED, code)
    assert.equal(r.supervisor.state.error.code, code)
    assert.equal(r.timers.length, 0, code)
  }
})

test('a live stream that ends has dropped; a film that ends has ended', async () => {
  const live = rig({ live: true })
  live.supervisor.start()
  await live.give()
  live.supervisor.playing()
  live.supervisor.ended()
  assert.equal(live.phase(), Phase.RETRYING)
  assert.deepEqual(live.supervisor.state.error, { player: 'The stream ended' })

  const film = rig({ live: false })
  film.supervisor.start()
  const id = await film.give()
  film.supervisor.playing()
  film.supervisor.ended()
  assert.equal(film.phase(), Phase.ENDED)
  assert.deepEqual(film.unloaded, [id])
  assert.equal(film.timers.length, 0)
  // And a complaint from the player as it winds down changes nothing.
  film.supervisor.dropped('late')
  assert.equal(film.phase(), Phase.ENDED)
})

test('stopped while the portal is thinking: the link, when it comes, is given straight back', async () => {
  const r = rig()
  r.supervisor.start()
  r.supervisor.stop()
  const id = await r.give()
  assert.deepEqual(r.loaded, [])
  assert.deepEqual(r.unloaded, [id])
  assert.equal(r.phase(), Phase.IDLE)
})

test('stopped while waiting to retry: nothing more happens', async () => {
  const r = rig()
  r.supervisor.start()
  await r.give()
  r.supervisor.dropped('gone')
  r.supervisor.stop()
  assert.equal(r.timers[0].cancelled, true)
  r.timers[0].fn()
  await settle()
  assert.equal(r.opens.length, 0)
  r.supervisor.start()
  r.supervisor.playing()
  r.supervisor.dropped('x')
  r.supervisor.ended()
  assert.equal(r.opens.length, 0)
  assert.equal(r.phase(), Phase.IDLE)
})

test('stopped while playing: the link is given back', async () => {
  const r = rig()
  r.supervisor.start()
  const id = await r.give()
  r.supervisor.playing()
  r.supervisor.stop()
  assert.deepEqual(r.unloaded, [id])
})

test('starting over drops what was playing and counts from nothing', async () => {
  const r = rig()
  r.supervisor.start()
  const first = await r.give()
  r.supervisor.dropped('x')
  await r.tick()
  await r.give()
  r.supervisor.dropped('x')
  assert.equal(r.supervisor.state.attempt, 2)
  r.supervisor.start()
  assert.equal(r.phase(), Phase.OPENING)
  assert.equal(r.supervisor.state.attempt, 0)
  assert.equal(r.timers[r.timers.length - 1].cancelled, true)
  assert.ok(r.unloaded.includes(first))
})

test('the policy by itself', () => {
  const policy = new RetryPolicy()
  assert.equal(policy.delayFor(0), null)
  assert.equal(policy.delayFor(1), 1000)
  assert.equal(policy.delayFor(2), 2000)
  assert.equal(policy.delayFor(3), 4000)
  assert.equal(policy.delayFor(4), null)
  assert.equal(new RetryPolicy(1, 500).delayFor(1), 500)
  assert.equal(new RetryPolicy(1, 500).delayFor(2), null)
  assert.equal(policy.transient(new ApiError('UNREACHABLE')), true)
  assert.equal(policy.transient(new ApiError('PORTAL_ACCOUNT_EXPIRED')), false)
})
