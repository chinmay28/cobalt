import { test } from 'node:test'
import assert from 'node:assert/strict'
import { Prefs } from '../app/js/prefs.js'
import { memory } from './storage.js'

test('the portal that was open last', () => {
  const prefs = new Prefs(memory())
  assert.equal(prefs.profile, null)
  prefs.profile = 'abc'
  assert.equal(prefs.profile, 'abc')
  prefs.profile = null
  assert.equal(prefs.profile, null)
})

test('channels watched lately, the latest first, each once', () => {
  const prefs = new Prefs(memory())
  assert.deepEqual(prefs.recent('p'), [])
  prefs.watched('p', '101')
  prefs.watched('p', '201')
  assert.deepEqual(prefs.watched('p', '101'), ['101', '201'])
  assert.deepEqual(prefs.recent('p'), ['101', '201'])
  assert.deepEqual(prefs.recent('other'), [])
})

test('only the last dozen', () => {
  const storage = memory()
  const prefs = new Prefs(storage)
  for (let n = 1; n <= 15; n++) prefs.watched('p', String(n))
  assert.equal(prefs.recent('p').length, 12)
  // Not only shown as a dozen: no more than that is kept.
  assert.equal(JSON.parse(storage.getItem('cobalt.recent.p')).length, 12)
  assert.equal(prefs.recent('p')[0], '15')
  assert.equal(prefs.recent('p')[11], '4')
})

test('the last channel is the one before the one on now', () => {
  const prefs = new Prefs(memory())
  assert.equal(prefs.previous('p', '101'), null)
  prefs.watched('p', '101')
  assert.equal(prefs.previous('p', '101'), null)
  prefs.watched('p', '201')
  assert.equal(prefs.previous('p', '201'), '101')
  // Before the one on now has counted as watched, the last one watched is it.
  assert.equal(prefs.previous('p', '302'), '201')
})

test('a portal that is removed is forgotten', () => {
  const prefs = new Prefs(memory())
  prefs.profile = 'p'
  prefs.watched('p', '101')
  prefs.watched('q', '5')
  prefs.forget('p')
  assert.equal(prefs.profile, null)
  assert.deepEqual(prefs.recent('p'), [])
  assert.deepEqual(prefs.recent('q'), ['5'])
  prefs.profile = 'q'
  prefs.forget('p')
  assert.equal(prefs.profile, 'q')
})

test('what cannot be read back, or kept, counts as nothing', () => {
  const storage = memory()
  const prefs = new Prefs(storage)
  storage.setItem('cobalt.profile', '{')
  storage.setItem('cobalt.recent.p', '{"not":"a list"}')
  assert.equal(prefs.profile, null)
  assert.deepEqual(prefs.recent('p'), [])
  storage.setItem('cobalt.recent.p', '["1", 2, null, "3"]')
  assert.deepEqual(prefs.recent('p'), ['1', '3'])
  storage.refuse()
  assert.doesNotThrow(() => prefs.watched('p', '9'))
})
