import { test } from 'node:test'
import assert from 'node:assert/strict'
import { opensAtStart } from '../app/js/opening.js'

const a = { id: 'a' }
const b = { id: 'b' }

test('the portal that was open last is opened again', () => {
  assert.equal(opensAtStart([a, b], 'b'), b)
})

test('the only portal there is is opened, whether or not it was open before', () => {
  assert.equal(opensAtStart([a], null), a)
  assert.equal(opensAtStart([a], 'gone'), a)
})

test('several portals and none of them the last: the list is shown', () => {
  assert.equal(opensAtStart([a, b], null), null)
  assert.equal(opensAtStart([a, b], 'gone'), null)
})

test('no portals: nothing to open', () => {
  assert.equal(opensAtStart([], null), null)
  assert.equal(opensAtStart([], 'a'), null)
})
