import { test } from 'node:test'
import assert from 'node:assert/strict'
import { TINTS, tint, monogram, Level, startsOn, tiled } from '../app/js/tiles.js'

test('a title keeps its tint, and the tints are the Android app\'s', () => {
  // The same figures as browse/TilesTest.kt: the two apps must agree.
  assert.deepEqual(['Sport', 'News', 'Kids', 'World News', '★ Favourites', 'All', 'Кино', ''].map(tint), [4, 3, 5, 1, 5, 1, 7, 0])
  assert.equal(tint('  Sport '), tint('Sport'), 'space around it does not count')
  for (const title of ['a', 'b', 'Drama', 'Documentaries 4K']) assert.ok(tint(title) >= 0 && tint(title) < TINTS)
})

test('a monogram: two words give their first letters, one gives its first two', () => {
  assert.equal(monogram('World News'), 'WN')
  assert.equal(monogram('sport'), 'Sp')
  assert.equal(monogram('X'), 'X')
  assert.equal(monogram('harbour news 24'), 'HN')
  assert.equal(monogram('4K films'), '4F')
})

test('a monogram passes over marks and symbols', () => {
  assert.equal(monogram('★ Favourites'), 'Fa')
  assert.equal(monogram('| UK | Sport'), 'US')
  assert.equal(monogram('🎬 Кино'), 'Ки')
  assert.equal(monogram('★ ★'), '')
  assert.equal(monogram(''), '')
  assert.equal(monogram(undefined), '')
})

test('live TV opens on the list it was left on, or on the wall of categories', () => {
  assert.equal(startsOn(null), Level.WALL)
  assert.equal(startsOn(''), Level.WALL)
  assert.equal(startsOn('g:3'), Level.LIST)
  assert.equal(startsOn('all'), Level.LIST)
})

test('channels are tiles on a phone unless a list was chosen, and never on a television', () => {
  assert.equal(tiled(null, true), true)
  assert.equal(tiled('tiles', true), true)
  assert.equal(tiled('list', true), false)
  assert.equal(tiled(null, false), false)
  assert.equal(tiled('tiles', false), false)
})
