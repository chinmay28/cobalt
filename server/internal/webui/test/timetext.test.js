import { test } from 'node:test'
import assert from 'node:assert/strict'
import { clock, span, remaining, progress, onNow, dayOf, guideDays } from '../app/js/timetext.js'

// Times are shown in the zone the tests run in, so they are built in it.
const at = (y, mo, d, h = 0, mi = 0) => new Date(y, mo - 1, d, h, mi).getTime()

test('a time of day', () => {
  assert.equal(clock(at(2026, 12, 21, 9, 5)), '09:05')
  assert.equal(clock(at(2026, 12, 21, 23, 59)), '23:59')
  assert.equal(clock(at(2026, 12, 21)), '00:00')
})

test('a position or a length', () => {
  assert.equal(span(0), '0:00')
  assert.equal(span(59_999), '0:59')
  assert.equal(span(125_000), '2:05')
  assert.equal(span(3_723_000), '1:02:03')
  assert.equal(span(-5), '0:00')
})

test('how much is left', () => {
  assert.equal(remaining(0, 8 * 60_000), '8 min left')
  assert.equal(remaining(48 * 60_000, 120 * 60_000), '1 h 12 min left')
  assert.equal(remaining(60 * 60_000, 120 * 60_000), '1 h 0 min left')
  assert.equal(remaining(119.9 * 60_000, 120 * 60_000), '1 min left')
})

test('how far through a programme now is', () => {
  const programme = { start: 1000, end: 2000 }
  assert.equal(progress(programme, 1000), 0)
  assert.equal(progress(programme, 1250), 0.25)
  assert.equal(progress(programme, 2000), 1)
  assert.equal(progress(programme, 500), 0)
  assert.equal(progress(programme, 9000), 1)
  assert.equal(progress({ start: 5, end: 5 }, 5), 0)
})

test('what is on now', () => {
  const list = [{ title: 'a', start: 0, end: 100 }, { title: 'b', start: 100, end: 200 }]
  assert.equal(onNow(list, 50).title, 'a')
  assert.equal(onNow(list, 100).title, 'b')
  assert.equal(onNow(list, 200), undefined)
  assert.equal(onNow([], 50), undefined)
})

test('a day as the guide asks for it', () => {
  assert.equal(dayOf(at(2026, 12, 21, 23, 59)), '2026-12-21')
  assert.equal(dayOf(at(2027, 1, 5)), '2027-01-05')
})

test('the days a guide offers: as far back as the portal keeps, to tomorrow', () => {
  const now = at(2026, 12, 31, 20)
  assert.deepEqual(guideDays(now, 0).map((d) => [d.date, d.label]), [['2026-12-31', 'Today'], ['2027-01-01', 'Tomorrow']])
  const days = guideDays(now, 3)
  assert.deepEqual(days.map((d) => d.date), ['2026-12-28', '2026-12-29', '2026-12-30', '2026-12-31', '2027-01-01'])
  assert.deepEqual(days.slice(2).map((d) => d.label), ['Yesterday', 'Today', 'Tomorrow'])
  assert.notEqual(days[0].label, '')
})
