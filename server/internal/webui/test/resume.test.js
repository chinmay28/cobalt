import { test } from 'node:test'
import assert from 'node:assert/strict'
import { Left, leftAt, ResumeBook } from '../app/js/resume.js'
import { memory } from './storage.js'

const MIN = 60_000
const film = (id, name = `Film ${id}`) => ({ id, name, section: 'vod', kind: 'playable', cmd: `cmd${id}` })

test('hardly begun, part-way, finished', () => {
  const twoHours = 120 * MIN
  assert.equal(leftAt(0, twoHours), Left.BARELY_STARTED)
  assert.equal(leftAt(10_000, twoHours), Left.BARELY_STARTED)
  assert.equal(leftAt(10_001, twoHours), Left.PART_WAY)
  assert.equal(leftAt(60 * MIN, twoHours), Left.PART_WAY)
  // The last thirtieth of something long: four minutes of two hours.
  assert.equal(leftAt(twoHours - 4 * MIN, twoHours), Left.PART_WAY)
  assert.equal(leftAt(twoHours - 4 * MIN + 1, twoHours), Left.FINISHED)
  assert.equal(leftAt(twoHours, twoHours), Left.FINISHED)
})

test('something short is finished within a minute of its end', () => {
  const tenMinutes = 10 * MIN
  assert.equal(leftAt(9 * MIN, tenMinutes), Left.PART_WAY)
  assert.equal(leftAt(9 * MIN + 1, tenMinutes), Left.FINISHED)
})

test('a length not known never finishes', () => {
  assert.equal(leftAt(5 * MIN, 0), Left.PART_WAY)
  assert.equal(leftAt(5 * MIN, -1), Left.PART_WAY)
  assert.equal(leftAt(5_000, 0), Left.BARELY_STARTED)
})

test('what was left part-way is kept, the one left last first', () => {
  const book = new ResumeBook(memory())
  book.left('p', film('1'), 20 * MIN, 100 * MIN, 'Films', 1000)
  book.left('p', film('2'), 30 * MIN, 100 * MIN, 'Films', 2000)
  assert.deepEqual(book.entries('p').map((e) => e.item.id), ['2', '1'])
  assert.equal(book.position('p', '1'), 20 * MIN)
  assert.equal(book.position('p', '3'), null)
  assert.deepEqual(book.entries('p')[0], { item: film('2'), positionMs: 30 * MIN, lengthMs: 100 * MIN, under: 'Films', at: 2000 })
})

test('a title appears once; leaving it again moves it to the front', () => {
  const book = new ResumeBook(memory())
  book.left('p', film('1'), 20 * MIN, 100 * MIN)
  book.left('p', film('2'), 20 * MIN, 100 * MIN)
  book.left('p', film('1'), 40 * MIN, 100 * MIN)
  assert.deepEqual(book.entries('p').map((e) => [e.item.id, e.positionMs]), [['1', 40 * MIN], ['2', 20 * MIN]])
})

test('leaving it at its end takes it out', () => {
  const book = new ResumeBook(memory())
  book.left('p', film('1'), 20 * MIN, 100 * MIN)
  assert.equal(book.left('p', film('1'), 99 * MIN + 30_000, 100 * MIN), null)
  assert.deepEqual(book.entries('p'), [])
})

test('hardly begun leaves what was kept before as it was', () => {
  const book = new ResumeBook(memory())
  assert.equal(book.left('p', film('1'), 5_000, 100 * MIN), null)
  assert.deepEqual(book.entries('p'), [])
  const kept = book.left('p', film('1'), 20 * MIN, 100 * MIN, 'Films', 1000)
  assert.deepEqual(book.left('p', film('1'), 5_000, 100 * MIN, 'Films', 2000), kept)
  assert.equal(book.position('p', '1'), 20 * MIN)
})

test('where it was opened from stands when not said again', () => {
  const book = new ResumeBook(memory())
  book.left('p', film('1'), 20 * MIN, 100 * MIN, 'Harbour Lights · Season 2')
  book.left('p', film('1'), 30 * MIN, 100 * MIN)
  assert.equal(book.entries('p')[0].under, 'Harbour Lights · Season 2')
})

test('at most so many are kept; the oldest falls off', () => {
  const book = new ResumeBook(memory(), 3)
  for (const id of ['1', '2', '3', '4']) book.left('p', film(id), 20 * MIN, 100 * MIN)
  assert.deepEqual(book.entries('p').map((e) => e.item.id), ['4', '3', '2'])
})

test('each portal keeps its own', () => {
  const book = new ResumeBook(memory())
  book.left('a', film('1'), 20 * MIN, 100 * MIN)
  book.left('b', film('2'), 20 * MIN, 100 * MIN)
  assert.deepEqual(book.entries('a').map((e) => e.item.id), ['1'])
  book.clear('a')
  assert.deepEqual(book.entries('a'), [])
  assert.deepEqual(book.entries('b').map((e) => e.item.id), ['2'])
})

test('one title can be forgotten', () => {
  const book = new ResumeBook(memory())
  book.left('p', film('1'), 20 * MIN, 100 * MIN)
  book.left('p', film('2'), 20 * MIN, 100 * MIN)
  book.remove('p', '1')
  assert.deepEqual(book.entries('p').map((e) => e.item.id), ['2'])
})

test('what cannot be read back counts as nothing kept', () => {
  const storage = memory()
  const book = new ResumeBook(storage)
  for (const damaged of ['{', '"text"', '{"a":1}', '[1, null, {"item": {}}, {"item": {"id": 7}, "positionMs": 5}]']) {
    storage.setItem(book.key('p'), damaged)
    assert.deepEqual(book.entries('p'), [], damaged)
  }
  // And it can be written over.
  book.left('p', film('1'), 20 * MIN, 100 * MIN)
  assert.equal(book.entries('p').length, 1)
})

test('storage that refuses keeps nothing, and breaks nothing', () => {
  const storage = memory()
  storage.refuse()
  const book = new ResumeBook(storage)
  assert.doesNotThrow(() => book.left('p', film('1'), 20 * MIN, 100 * MIN))
  assert.deepEqual(book.entries('p'), [])
})

test('a listener hears of every change, until it stops listening', () => {
  const book = new ResumeBook(memory())
  let heard = 0
  const stop = book.subscribe(() => heard++)
  book.left('p', film('1'), 20 * MIN, 100 * MIN)
  book.remove('p', '1')
  book.clear('p')
  assert.equal(heard, 3)
  stop()
  book.left('p', film('1'), 20 * MIN, 100 * MIN)
  assert.equal(heard, 3)
})
