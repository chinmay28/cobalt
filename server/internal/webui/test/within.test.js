import { test } from 'node:test'
import assert from 'node:assert/strict'
import { ALL, CONTINUE, listing, named } from '../app/js/within.js'

test('a search asks for the category on show, not the whole section', () => {
  assert.deepEqual(listing('series', '7', ' night '), { section: 'series', category: '7', search: 'night' })
})

test('in All, a search looks through every category', () => {
  assert.deepEqual(listing('vod', ALL, 'night'), { section: 'vod', category: ALL, search: 'night' })
  assert.deepEqual(listing('vod', undefined, 'night'), { section: 'vod', category: ALL, search: 'night' })
})

test('with nothing typed, the category is listed as it is', () => {
  assert.deepEqual(listing('vod', '7'), { section: 'vod', category: '7' })
  assert.deepEqual(listing('vod', '7', '   '), { section: 'vod', category: '7' })
})

test('what was left part-way is never asked of the portal, searched or not', () => {
  assert.equal(listing('vod', CONTINUE), null)
  assert.equal(listing('vod', CONTINUE, 'night'), null)
})

test('what is in hand is searched by name, whatever the case', () => {
  const items = [{ id: '1', name: 'Night Shift' }, { id: '2', name: 'Salt and Iron' }, { id: '3', name: 'Midnight' }, { id: '4' }]
  assert.deepEqual(named(items, ' NIGHT ').map((i) => i.id), ['1', '3'])
  assert.equal(named(items, '  '), items)
  assert.deepEqual(named(items, 'harbour'), [])
})
