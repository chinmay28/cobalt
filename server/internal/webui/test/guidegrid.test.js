import { test } from 'node:test'
import assert from 'node:assert/strict'
import { GridWindow, HALF_HOUR, MIN_GAP } from '../app/js/guidegrid.js'

const MIN = 60_000
const at = (h, m = 0) => Date.UTC(2026, 11, 21, h, m)
const p = (title, from, to) => ({ title, start: from, end: to })
const shape = (cells) => cells.map((c) => [c.programme ? c.programme.title : null, (c.end - c.start) / MIN])

test('the window starts at the half hour now is in', () => {
  const w = GridWindow.at(at(20, 47))
  assert.equal(w.start, at(20, 30))
  assert.equal(w.end, at(23, 30))
  assert.equal(GridWindow.at(at(20, 30)).start, at(20, 30))
  assert.equal(GridWindow.at(at(20, 29), 1).end, at(21, 0))
  assert.throws(() => new GridWindow(5, 5), RangeError)
})

test('a tick every half hour, the end not among them', () => {
  const w = GridWindow.at(at(20, 47))
  assert.deepEqual(w.ticks(), [at(20, 30), at(21, 0), at(21, 30), at(22, 0), at(22, 30), at(23, 0)])
})

test('where a moment falls across the window, and no further either way', () => {
  const w = new GridWindow(at(20), at(22))
  assert.equal(w.fraction(at(21)), 0.5)
  assert.equal(w.fraction(at(19)), 0)
  assert.equal(w.fraction(at(23)), 1)
})

test('programmes are cut to the window and fill it end to end', () => {
  const w = new GridWindow(at(20), at(23))
  const cells = w.cells([p('Early', at(19), at(20, 40)), p('Mid', at(20, 40), at(22)), p('Late', at(22), at(24))])
  assert.deepEqual(shape(cells), [['Early', 40], ['Mid', 80], ['Late', 60]])
  assert.equal(cells[0].start, w.start)
  assert.equal(cells[2].end, w.end)
})

test('time nothing is listed for is an empty cell', () => {
  const w = new GridWindow(at(20), at(23))
  assert.deepEqual(shape(w.cells([p('One', at(20, 30), at(21)), p('Two', at(22), at(22, 30))])),
    [[null, 30], ['One', 30], [null, 60], ['Two', 30], [null, 30]])
  assert.deepEqual(shape(w.cells([])), [[null, 180]])
})

test('a gap under two minutes is taken up by the programme after it, a sliver at the end by the last', () => {
  const w = new GridWindow(at(20), at(23))
  const cells = w.cells([p('One', at(20, 1), at(21)), p('Two', at(21, 1), at(22, 59))])
  assert.deepEqual(shape(cells), [['One', 60], ['Two', 120]])
  assert.equal(MIN_GAP, 2 * MIN)
  const longer = w.cells([p('One', at(20, 2), at(22, 58))])
  assert.deepEqual(shape(longer), [[null, 2], ['One', 176], [null, 2]])
})

test('one wholly outside is left out, an overlap is cut to what the one before left, any order is put right', () => {
  const w = new GridWindow(at(20), at(23))
  const cells = w.cells([p('B', at(20, 30), at(21, 30)), p('Before', at(18), at(19)), p('A', at(20), at(21)), p('After', at(23), at(24))])
  assert.deepEqual(shape(cells), [['A', 60], ['B', 30], [null, 90]])
  assert.equal(HALF_HOUR, 30 * MIN)
})
