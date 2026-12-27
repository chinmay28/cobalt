import { test } from 'node:test'
import assert from 'node:assert/strict'
import { Frames, blank, covers, frameSize } from '../app/js/frames.js'
import { listsOf } from '../app/js/screens/live.js'

/** A Storage in memory that holds `room` characters and no more. */
function store(room = Infinity) {
  const kept = new Map()
  const used = () => [...kept.values()].reduce((n, v) => n + v.length, 0)
  return {
    kept,
    getItem: (k) => (kept.has(k) ? kept.get(k) : null),
    setItem(k, v) {
      const before = kept.get(k)
      kept.set(k, String(v))
      if (used() > room) {
        if (before === undefined) kept.delete(k)
        else kept.set(k, before)
        throw new Error('QuotaExceededError')
      }
    },
    removeItem: (k) => kept.delete(k),
  }
}

test('a still is kept no wider than a tile wants, in the picture\'s shape', () => {
  // The same figures as browse/FramesTest.kt: the two apps must agree.
  assert.deepEqual(frameSize(1920, 1080), { width: 320, height: 180 })
  assert.deepEqual(frameSize(720, 576), { width: 320, height: 256 })
  assert.deepEqual(frameSize(200, 100), { width: 200, height: 100 }, 'never enlarged')
  assert.deepEqual(frameSize(4000, 3), { width: 320, height: 1 })
  assert.equal(frameSize(0, 1080), null)
  assert.equal(frameSize(1920, 0), null)
})

test('a picture that is nothing but black is no still', () => {
  assert.equal(blank([0, 0, 0, 255, 10, 24, 3, 255]), true)
  assert.equal(blank([0, 0, 0, 255, 0, 25, 0, 255]), false)
  assert.equal(blank([]), true)
})

test('a category shows the still of the channel watched last in it', () => {
  // The same figures as browse/FramesTest.kt.
  const lists = { a: ['all', 'news'], b: ['all', 'fav', 'sport'], c: ['all', 'sport'], d: ['films'] }
  const of = (id) => lists[id] || []
  const found = covers(['a', 'gone', 'b', 'c', 'd'], (id) => id !== 'a', of)
  assert.deepEqual(Object.fromEntries(found), { all: 'b', fav: 'b', sport: 'b', films: 'd' }, 'a has no still, and news has nothing else')
  assert.deepEqual(Object.fromEntries(covers(['c', 'b'], () => true, of)), { all: 'c', sport: 'c', fav: 'b' })
  assert.equal(covers([], () => true, of).size, 0)
  assert.equal(covers(['a', 'b'], () => false, of).size, 0)
})

test('a channel is in All unless its category is hidden, in Recent, in its own, and in Favourites if it is one', () => {
  const channel = { id: '7', genreId: 'n' }
  assert.deepEqual(listsOf(channel, new Set(), []), ['all', 'recent', 'g:n'])
  assert.deepEqual(listsOf(channel, new Set(['7']), ['g:n']), ['fav', 'recent', 'g:n'])
  assert.deepEqual(listsOf(undefined, new Set(), []), [])
})

test('stills are kept for each portal, and the newest of them', () => {
  const frames = new Frames(store(), 2)
  let told = 0
  frames.subscribe(() => told++)
  assert.equal(frames.get('p', 'a'), null)
  assert.equal(frames.set('p', 'a', 'data:a'), true)
  frames.set('p', 'b', 'data:b')
  frames.set('q', 'a', 'data:other')
  assert.equal(frames.get('p', 'a'), 'data:a')
  assert.equal(frames.get('q', 'a'), 'data:other')
  frames.set('p', 'a', 'data:a2')
  assert.deepEqual(frames.ids('p'), ['a', 'b'])
  frames.set('p', 'c', 'data:c')
  assert.deepEqual(frames.ids('p'), ['c', 'a'], 'the one kept longest ago went')
  assert.equal(frames.get('p', 'b'), null)
  assert.equal(frames.get('p', 'a'), 'data:a2')
  assert.equal(told, 5)
  assert.equal(frames.set('p', '', 'data:x'), false)
})

test('a portal\'s stills go with it, and no other\'s', () => {
  const s = store()
  const frames = new Frames(s)
  frames.set('p', 'a', 'data:a')
  frames.set('q', 'a', 'data:other')
  frames.forget('p')
  assert.deepEqual(frames.ids('p'), [])
  assert.equal(frames.get('p', 'a'), null)
  assert.equal(frames.get('q', 'a'), 'data:other')
  assert.deepEqual([...s.kept.keys()].filter((k) => k.includes('.p.')), [])
})

test('a full Storage loses the older stills to make room, and never names one it has not got', () => {
  const big = 'x'.repeat(100)
  const s = store(380)
  const frames = new Frames(s)
  for (const id of ['a', 'b', 'c']) assert.equal(frames.set('p', id, big), true)
  assert.equal(frames.set('p', 'd', big), true, 'the older half went')
  assert.equal(frames.ids('p')[0], 'd')
  for (const id of frames.ids('p')) assert.equal(frames.get('p', id), big)
  assert.equal(frames.get('p', 'a'), null)

  const none = new Frames(store(10))
  assert.equal(none.set('p', 'a', big), false)
  assert.deepEqual(none.ids('p'), [])
  assert.equal(none.get('p', 'a'), null)
})

test('stills are this browser\'s own: their keys are not the shape that goes to the server', () => {
  const s = store()
  new Frames(s).set('portal-1', 'ch_9', 'data:a')
  const shape = /^cobalt\.([a-z0-9][a-z0-9_-]*)\.([A-Za-z0-9_-]+)$/
  for (const key of s.kept.keys()) assert.equal(shape.test(key), false, key)
})
