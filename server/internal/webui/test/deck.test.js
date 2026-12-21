import { test } from 'node:test'
import assert from 'node:assert/strict'
import { Deck, staysOn } from '../app/js/deck.js'

/** A browser history, as far as the deck uses one: `steps` are its states, `at` where it is. */
function rig(screens = 1) {
  const h = { steps: [{ depth: 0 }], at: 0, screens }
  const history = {
    pushState(state) {
      h.steps = h.steps.slice(0, h.at + 1).concat([state])
      h.at++
    },
    back() {
      h.at--
      h.deck.popped(h.steps[h.at])
    },
  }
  h.deck = new Deck({ history, depth: () => h.screens })
  h.changes = 0
  h.deck.subscribe(() => h.changes++)
  return h
}

const news = { id: 'c1', name: 'News' }
const sport = { id: 'c2', name: 'Sport' }
const film = { id: 'f1', name: 'A film' }

test('only a channel on now plays on when the full screen is left', () => {
  assert.ok(staysOn({ channel: news }))
  assert.ok(!staysOn({ item: film }))
  assert.ok(!staysOn({ catchup: { id: 'p' }, channel: news }))
  assert.ok(!staysOn(null))
})

test('putting something on fills the screen, as one step of history', () => {
  const h = rig(1)
  h.deck.play({ play: { channel: news }, channels: [news, sport] })
  assert.ok(h.deck.full)
  assert.equal(h.deck.above, 1)
  assert.deepEqual(h.steps, [{ depth: 0 }, { depth: 0, deck: true }])
  assert.deepEqual(h.deck.current.channels, [news, sport])
  assert.deepEqual(h.deck.current.queue, [])
  assert.equal(h.changes, 1)
})

test('back from a channel leaves it playing small; shown again it is full again', () => {
  const h = rig()
  h.deck.play({ play: { channel: news } })
  const key = h.deck.current.key
  h.deck.back()
  assert.ok(!h.deck.full)
  assert.equal(h.deck.current.key, key, 'the same sitting: nothing is tuned again')
  h.deck.show()
  assert.ok(h.deck.full)
  assert.equal(h.at, 1)
  h.deck.show()
  assert.equal(h.steps.length, 2, 'showing what is full is no new step')
})

test('back from a film stops it', () => {
  const h = rig()
  h.deck.play({ play: { item: film } })
  h.deck.back()
  assert.equal(h.deck.current, null)
  assert.ok(!h.deck.full)
  assert.equal(h.at, 0)
})

test('stopping what is full takes its step back; stopping what is small does not', () => {
  const h = rig()
  h.deck.play({ play: { channel: news } })
  h.deck.stop()
  assert.equal(h.deck.current, null)
  assert.equal(h.at, 0)
  h.deck.play({ play: { channel: news } })
  h.deck.back()
  h.deck.stop()
  assert.equal(h.deck.current, null)
  assert.equal(h.at, 0)
  h.deck.stop()
  assert.equal(h.at, 0, 'stopping nothing does nothing')
})

test('a channel can be put on small, without a step of history', () => {
  const h = rig()
  h.deck.play({ play: { channel: news } }, { full: false })
  assert.ok(!h.deck.full)
  assert.equal(h.steps.length, 1)
})

test('another channel in the same sitting keeps the sitting, and its list', () => {
  const h = rig()
  h.deck.play({ play: { channel: news }, channels: [news, sport] })
  const key = h.deck.current.key
  h.deck.retune({ channel: sport })
  assert.equal(h.deck.current.key, key)
  assert.deepEqual(h.deck.current.play, { channel: sport })
  assert.deepEqual(h.deck.current.channels, [news, sport])
  assert.ok(h.deck.isOn({ channel: sport }))
  assert.ok(!h.deck.isOn({ channel: news }))
})

test('putting on something new while something plays is a new sitting, and no second step', () => {
  const h = rig()
  h.deck.play({ play: { channel: news } })
  const key = h.deck.current.key
  h.deck.play({ play: { item: film } })
  assert.notEqual(h.deck.current.key, key)
  assert.equal(h.steps.length, 2)
  assert.ok(h.deck.isOn({ item: film }))
  assert.ok(!h.deck.isOn({ item: { id: 'other' } }))
  assert.ok(!h.deck.isOn({ channel: news }))
})

test('a programme watched again is not the channel it was on', () => {
  const h = rig()
  h.deck.play({ play: { catchup: { id: 'p1' }, channel: news } })
  assert.ok(!h.deck.isOn({ channel: news }))
  assert.ok(h.deck.isOn({ catchup: { id: 'p1' }, channel: news }))
})

test('a screen opened over the full deck is on top of it; back from that leaves the deck full', () => {
  const h = rig(1)
  h.deck.play({ play: { channel: news } })
  // What nav.push does: one more screen, one more step that still says the deck is full.
  h.screens = 2
  h.steps.push({ depth: 1, deck: true })
  h.at++
  assert.equal(h.deck.above, 1)
  h.screens = 1
  h.deck.back()
  assert.ok(h.deck.full)
  h.deck.back()
  assert.ok(!h.deck.full)
})

test('what the player says of itself is passed on once per change', () => {
  const h = rig()
  h.deck.play({ play: { channel: news } }, { full: false })
  const before = h.changes
  h.deck.report({ phase: 'playing', blocked: false })
  h.deck.report({ phase: 'playing', blocked: false })
  assert.equal(h.changes, before + 1)
  assert.equal(h.deck.status.phase, 'playing')
})
