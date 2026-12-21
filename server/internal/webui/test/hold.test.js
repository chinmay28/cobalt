import { test } from 'node:test'
import assert from 'node:assert/strict'
import { KeyHold, HOLD_MS } from '../app/js/hold.js'

/** Timers by hand: `run()` fires what is due. */
function clockwork() {
  const timers = new Map()
  let n = 0
  return {
    setTimer: (fn, ms) => { timers.set(++n, { fn, ms }); return n },
    clearTimer: (id) => timers.delete(id),
    run() {
      for (const [id, t] of [...timers]) { timers.delete(id); t.fn() }
    },
    timers,
  }
}

function rig() {
  const clock = clockwork()
  const said = []
  const keys = new KeyHold(clock)
  const on = { tap: () => said.push('tap'), hold: () => said.push('hold') }
  return { clock, said, keys, on }
}

test('pressed and let go is a tap', () => {
  const { clock, said, keys, on } = rig()
  keys.down('Enter', on)
  assert.equal([...clock.timers.values()][0].ms, HOLD_MS)
  keys.up('Enter')
  assert.deepEqual(said, ['tap'])
  clock.run()
  assert.deepEqual(said, ['tap'], 'nothing later')
})

test('kept down is a hold, and letting go then is nothing more', () => {
  const { clock, said, keys, on } = rig()
  keys.down('Enter', on)
  keys.down('Enter', on) // the key repeating
  keys.down('Enter', on)
  clock.run()
  keys.up('Enter')
  assert.deepEqual(said, ['hold'])
})

test('another key let go is not this one', () => {
  const { said, keys, on } = rig()
  keys.down('Enter', on)
  keys.up('ArrowDown')
  assert.deepEqual(said, [])
  keys.up('Enter')
  assert.deepEqual(said, ['tap'])
  keys.up('Enter')
  assert.deepEqual(said, ['tap'], 'let go twice is one tap')
})

test('a key forgotten is neither', () => {
  const { clock, said, keys, on } = rig()
  keys.down('Enter', on)
  keys.cancel()
  clock.run()
  keys.up('Enter')
  assert.deepEqual(said, [])
})

test('a second key takes over from the first', () => {
  const { clock, said, keys } = rig()
  keys.down('Enter', { tap: () => said.push('tap1'), hold: () => said.push('hold1') })
  keys.down('Select', { tap: () => said.push('tap2'), hold: () => said.push('hold2') })
  clock.run()
  assert.deepEqual(said, ['hold2'])
})
