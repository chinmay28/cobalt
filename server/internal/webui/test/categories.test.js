import { test } from 'node:test'
import assert from 'node:assert/strict'
import { CategoryPrefs, arrange, matching, counts } from '../app/js/categories.js'

const entries = [
  { id: '*', title: 'All' }, { id: 'fav', title: 'Favourites' },
  { id: '1', title: 'News' }, { id: '2', title: 'Sport' }, { id: '3', title: 'Kids' }, { id: '4', title: 'World News' },
]
const ids = (list) => list.map((e) => e.id)

test('a category is pinned, hidden or neither, never both', () => {
  let p = new CategoryPrefs().withPinned('2', true).withPinned('1', true)
  assert.deepEqual(p.pinned, ['2', '1'])
  assert.equal(p.withPinned('2', true), p, 'pinning what is pinned changes nothing')
  p = p.withHidden('2', true)
  assert.deepEqual([p.pinned, p.hidden], [['1'], ['2']], 'hiding unpins')
  p = p.withPinned('2', true)
  assert.deepEqual([p.pinned, p.hidden], [['1', '2'], []], 'pinning shows again')
  assert.deepEqual(p.withPinned('1', false).pinned, ['2'])
  assert.deepEqual(p.withHidden('9', true).withHidden('9', false).hidden, [])
})

test('fixed first, then pinned in pinning order, then the rest in the portal\'s order', () => {
  const prefs = new CategoryPrefs(['3', '1'], ['2'])
  const shelf = arrange(entries, prefs, ['*', 'fav'])
  assert.deepEqual(ids(shelf.fixed), ['*', 'fav'])
  assert.deepEqual(ids(shelf.pinned), ['3', '1'])
  assert.deepEqual(ids(shelf.rest), ['4'])
  assert.deepEqual(ids(shelf.hidden), ['2'])
  assert.deepEqual(ids(shelf.shown), ['*', 'fav', '3', '1', '4'])
})

test('a fixed category is never pinned away or hidden', () => {
  const shelf = arrange(entries, new CategoryPrefs(['fav'], ['*']), ['*', 'fav'])
  assert.deepEqual(ids(shelf.fixed), ['*', 'fav'])
  assert.deepEqual(ids(shelf.pinned), [])
  assert.deepEqual(ids(shelf.hidden), [])
})

test('a pin for a category the portal no longer sends is left alone', () => {
  const prefs = new CategoryPrefs(['gone', '1'], ['also-gone'])
  const shelf = arrange(entries, prefs, ['*'])
  assert.deepEqual(ids(shelf.pinned), ['1'])
  assert.deepEqual(prefs.pinned, ['gone', '1'])
})

test('a pinned category moves past its nearest neighbour that is on show', () => {
  const prefs = new CategoryPrefs(['1', 'gone', '2', '3'])
  const present = (id) => id !== 'gone'
  assert.deepEqual(prefs.moved('2', -1, present).pinned, ['2', '1', 'gone', '3'])
  assert.deepEqual(prefs.moved('1', 1, present).pinned, ['gone', '2', '1', '3'])
  assert.deepEqual(prefs.moved('2', 1, present).pinned, ['1', 'gone', '3', '2'])
  assert.equal(prefs.moved('1', -1, present), prefs, 'the first has nowhere higher')
  assert.equal(prefs.moved('3', 1, present), prefs, 'the last has nowhere lower')
  assert.equal(prefs.moved('nope', 1), prefs)
  assert.equal(prefs.moved('2', 0), prefs)
})

test('kept as JSON and read back; anything else is nothing pinned', () => {
  const prefs = new CategoryPrefs(['3', '1'], ['9', '2'])
  const back = CategoryPrefs.from(JSON.parse(JSON.stringify(prefs)))
  assert.deepEqual([back.pinned, back.hidden], [['3', '1'], ['2', '9']])
  for (const junk of [null, undefined, 'x', 4, [], { pinned: 'no' }, { pinned: [1, null, '5'], hidden: {} }]) {
    const p = CategoryPrefs.from(junk)
    assert.ok(Array.isArray(p.pinned) && Array.isArray(p.hidden))
  }
  assert.deepEqual(CategoryPrefs.from({ pinned: [1, null, '5'] }).pinned, ['5'])
  // One id in both: pinned wins, as the later choice would have.
  const both = CategoryPrefs.from({ pinned: ['1'], hidden: ['1', '2'] })
  assert.deepEqual([both.pinned, both.hidden], [['1'], ['2']])
})

test('finding a category by every word typed, whatever the case', () => {
  const shelf = arrange(entries, new CategoryPrefs(['4'], ['1']), ['*'])
  const found = matching(shelf, '  NEWS ')
  assert.deepEqual(ids(found.pinned), ['4'])
  assert.deepEqual(ids(found.hidden), ['1'])
  assert.deepEqual(ids(found.shown), ['4'])
  assert.deepEqual(ids(matching(shelf, 'world news').shown), ['4'])
  assert.deepEqual(ids(matching(shelf, 'news kids').shown), [])
  assert.equal(matching(shelf, '   '), shelf)
})

test('how many channels each genre holds', () => {
  const got = counts([{ genreId: '1' }, { genreId: '2' }, { genreId: '1' }])
  assert.equal(got.get('1'), 2)
  assert.equal(got.get('2'), 1)
  assert.equal(got.get('3'), undefined)
})
