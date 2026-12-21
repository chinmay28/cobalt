import { test } from 'node:test'
import assert from 'node:assert/strict'
import { nearest, clip } from '../app/js/spatial.js'

const box = (left, top, width = 100, height = 40) => ({ left, top, right: left + width, bottom: top + height })

test('a column: down is the next one down, up the next one up', () => {
  const column = [box(0, 0), box(0, 50), box(0, 100), box(0, 150)]
  assert.equal(nearest(column[1], column, 'down'), 2)
  assert.equal(nearest(column[1], column, 'up'), 0)
  assert.equal(nearest(column[3], column, 'down'), -1)
  assert.equal(nearest(column[0], column, 'up'), -1)
})

test('a row: right and left', () => {
  const row = [box(0, 0), box(110, 0), box(220, 0)]
  assert.equal(nearest(row[0], row, 'right'), 1)
  assert.equal(nearest(row[2], row, 'left'), 1)
  assert.equal(nearest(row[2], row, 'right'), -1)
  assert.equal(nearest(row[1], row, 'down'), -1)
})

test('straight ahead and far beats close and off to one side', () => {
  const from = box(0, 0)
  const ahead = box(0, 300)
  const aside = box(180, 60)
  assert.equal(nearest(from, [aside, ahead], 'down'), 1)
})

test('a grid: down keeps to the column', () => {
  const grid = []
  for (let row = 0; row < 3; row++) for (let col = 0; col < 4; col++) grid.push(box(col * 110, row * 50))
  assert.equal(nearest(grid[1], grid, 'down'), 5)
  assert.equal(nearest(grid[5], grid, 'right'), 6)
  assert.equal(nearest(grid[6], grid, 'up'), 2)
})

test('the last row of a ragged grid is reached from the column above its gap', () => {
  const grid = [box(0, 0), box(110, 0), box(220, 0), box(0, 50)]
  assert.equal(nearest(grid[2], grid, 'down'), 3)
})

test('what is level with it is not below it', () => {
  // A tall poster, and a button beside it that starts lower down but ends
  // no lower: Down from the poster must not go sideways to it.
  const poster = box(300, 0, 100, 260)
  const beside = box(0, 200, 100, 40)
  assert.equal(nearest(poster, [beside], 'down'), -1)
  // Leftwards it is fair game.
  assert.equal(nearest(poster, [beside], 'left'), 0)
})

test('a hair of overlap still counts as beyond', () => {
  const from = box(0, 0, 100, 40)
  const touching = box(0, 38, 100, 40)
  assert.equal(nearest(from, [touching], 'down'), 0)
  const overlapping = box(0, 30, 100, 40)
  assert.equal(nearest(from, [overlapping], 'down'), -1)
})

test('of two as near as each other, the one more nearly in line', () => {
  const from = box(100, 0, 100, 40)
  const left = box(0, 50, 120, 40)
  const right = box(90, 50, 120, 40)
  assert.equal(nearest(from, [left, right], 'down'), 1)
})

test('nothing to choose from', () => {
  assert.equal(nearest(box(0, 0), [], 'down'), -1)
})

test('what is scrolled out of a list is, from outside, at the edge it will come in from', () => {
  const list = { left: 400, top: 100, right: 900, bottom: 600 }
  // Scrolled off the top: its coordinates put it up beside the page's heading.
  assert.deepEqual(clip({ left: 400, top: 20, right: 900, bottom: 60 }, list), { left: 400, top: 100, right: 900, bottom: 100 })
  // Half showing: the half that shows.
  assert.deepEqual(clip({ left: 400, top: 80, right: 900, bottom: 140 }, list), { left: 400, top: 100, right: 900, bottom: 140 })
  // Showing whole: as it is.
  assert.deepEqual(clip({ left: 420, top: 200, right: 880, bottom: 240 }, list), { left: 420, top: 200, right: 880, bottom: 240 })
  // Off the bottom, and wider than the list.
  assert.deepEqual(clip({ left: 300, top: 700, right: 1000, bottom: 740 }, list), { left: 400, top: 600, right: 900, bottom: 600 })
})

test('so a row scrolled out of sight does not steal a move meant for what is on show', () => {
  // A button at the top of a side column; to its right a row of chips, and
  // under them a list whose first row is scrolled up out of sight, to where
  // the button is level with it.
  const button = box(0, 25, 200, 40)
  const chip = box(420, 72, 100, 34)
  const hiddenRow = { left: 420, top: 20, right: 1200, bottom: 62 }
  const list = { left: 420, top: 110, right: 1200, bottom: 700 }
  assert.equal(nearest(button, [hiddenRow, chip], 'right'), 0, 'by its coordinates the hidden row wins')
  assert.equal(nearest(button, [clip(hiddenRow, list), chip], 'right'), 1, 'seen through its list, the chip does')
})
