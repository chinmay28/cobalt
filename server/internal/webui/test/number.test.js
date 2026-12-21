import { test } from 'node:test'
import assert from 'node:assert/strict'
import { ChannelNumberEntry } from '../app/js/number.js'

test('digits gather into a number, taken when the pause is long enough', () => {
  const entry = new ChannelNumberEntry()
  assert.equal(entry.isEmpty, true)
  assert.equal(entry.push(1), false)
  assert.equal(entry.push(2), false)
  assert.equal(entry.digits, '12')
  assert.equal(entry.take(), 12)
  assert.equal(entry.isEmpty, true)
  assert.equal(entry.take(), null)
})

test('four digits are a whole number without waiting', () => {
  const entry = new ChannelNumberEntry()
  assert.equal(entry.push(1), false)
  assert.equal(entry.push(0), false)
  assert.equal(entry.push(0), false)
  assert.equal(entry.push(5), true)
  assert.equal(entry.take(), 1005)
})

test('a leading zero is no number', () => {
  const entry = new ChannelNumberEntry()
  assert.equal(entry.push(0), false)
  assert.equal(entry.isEmpty, true)
  entry.push(7)
  entry.push(0)
  assert.equal(entry.take(), 70)
})

test('a digit after a whole number starts another', () => {
  const entry = new ChannelNumberEntry(2)
  entry.push(4)
  assert.equal(entry.push(2), true)
  assert.equal(entry.push(9), false)
  assert.equal(entry.digits, '9')
})

test('clear forgets what was typed', () => {
  const entry = new ChannelNumberEntry()
  entry.push(3)
  entry.clear()
  assert.equal(entry.take(), null)
})

test('only digits, and at least one of them', () => {
  const entry = new ChannelNumberEntry()
  assert.throws(() => entry.push(10), RangeError)
  assert.throws(() => entry.push(-1), RangeError)
  assert.throws(() => entry.push(1.5), RangeError)
  assert.throws(() => new ChannelNumberEntry(0), RangeError)
})
