import { test } from 'node:test'
import assert from 'node:assert/strict'
import { matchChannels } from '../app/js/find.js'

const channels = [
  { id: 'a', number: 1, name: 'Harbour One' }, { id: 'b', number: 2, name: 'News 24' },
  { id: 'c', number: 12, name: 'World News' }, { id: 'd', number: 24, name: 'Sport Two' },
  { id: 'e', number: 101, name: 'news at ten' },
]
const ids = (list) => list.map((c) => c.id).join('')

test('by every word of the name, whatever the case: names that begin with it first, then by number', () => {
  assert.equal(ids(matchChannels(channels, 'news')), 'bec')
  assert.equal(ids(matchChannels(channels, 'NEWS ten')), 'e')
  assert.equal(ids(matchChannels(channels, 'nothing')), '')
})

test('by number: that channel first, then names that hold the digits', () => {
  assert.equal(ids(matchChannels(channels, '24')), 'db')
  assert.equal(ids(matchChannels(channels, '2')), 'b', 'one digit finds its channel and nothing by name')
  assert.equal(ids(matchChannels(channels, '999')), '')
})

test('too little typed finds nothing by name', () => {
  assert.equal(ids(matchChannels(channels, 'n')), '')
  assert.equal(ids(matchChannels(channels, '   ')), '')
})

test('no more than asked for', () => {
  const many = Array.from({ length: 50 }, (_, i) => ({ id: String(i), number: i + 1, name: `News ${i}` }))
  assert.equal(matchChannels(many, 'news').length, 30)
  assert.equal(matchChannels(many, 'news', 5).length, 5)
})
