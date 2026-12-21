import { test } from 'node:test'
import assert from 'node:assert/strict'
import { inRun, among, around, sameList } from '../app/js/episodes.js'

const season = { section: 'series', movie: '10', season: '1' }
const ep = (n, extra = {}) => ({ id: `e${n}`, name: `Episode ${n}`, kind: 'episode', plays: true, parent: season, ...extra })
const film = { id: 'f1', name: 'A film', kind: 'playable', plays: true, parent: { section: 'vod', category: '5' } }
const names = (n) => [n.previous && n.previous.id, n.next && n.next.id]

test('two queries are one list whatever is left out', () => {
  assert.ok(sameList({ section: 'vod' }, { section: 'vod', category: '*', search: '' }))
  assert.ok(!sameList({ section: 'vod', category: '5' }, { section: 'vod' }))
  assert.ok(!sameList(season, { ...season, season: '2' }))
  assert.ok(!sameList(null, season))
})

test('an episode or an album track is one of a run; a film is not, nor a file of an episode', () => {
  assert.ok(inRun(ep(1)))
  assert.ok(inRun({ id: 't1', kind: 'playable', plays: true, parent: { section: 'audioclub', album: '3' } }))
  assert.ok(!inRun(film))
  assert.ok(!inRun({ ...ep(1), plays: false }))
  assert.ok(!inRun({ id: 'x', kind: 'playable', plays: true, parent: { ...season, episode: '7' } }))
  assert.ok(!inRun(null))
})

test('neighbours in the list it came from, passing over what only opens', () => {
  const list = [ep(1), { id: 's', kind: 'season', plays: false, parent: season }, ep(2), ep(3)]
  assert.deepEqual(names(among(list, ep(2))), ['e1', 'e3'])
  assert.deepEqual(names(among(list, ep(1))), [null, 'e2'])
  assert.deepEqual(names(among(list, ep(3))), ['e2', null])
  assert.equal(among(list, ep(9)), null)
})

test('what a search found beside it is no neighbour', () => {
  const other = { id: 'o', kind: 'episode', plays: true, parent: { ...season, season: '2' } }
  assert.deepEqual(names(among([other, ep(1), film], ep(1))), [null, null])
})

test('the list it was picked from settles it without asking the portal', async () => {
  let asked = 0
  const fetch = async () => { asked++; return { items: [], total: 0, totalKnown: true } }
  assert.deepEqual(names(await around(ep(2), { shown: [ep(1), ep(2), ep(3)], fetch })), ['e1', 'e3'])
  assert.deepEqual(names(await around(ep(3), { shown: [ep(1), ep(2), ep(3)], shownComplete: true, fetch })), ['e2', null])
  assert.equal(asked, 0)
})

test('the last one shown of a list not yet loaded to its end asks for the season', async () => {
  const pages = { 1: [ep(1), ep(2)], 2: [ep(3), ep(4)] }
  const asked = []
  const fetch = async (query, page) => { asked.push([query, page]); return { items: pages[page] || [], total: 4, totalKnown: true } }
  assert.deepEqual(names(await around(ep(2), { shown: [ep(1), ep(2)], fetch })), ['e1', 'e3'])
  assert.deepEqual(asked, [[season, 1], [season, 2]])
})

test('picked from somewhere else, the season is read a page at a time until the next turns up', async () => {
  const pages = { 1: [ep(1), ep(2)], 2: [ep(3), ep(4)], 3: [ep(5)] }
  let asked = 0
  const fetch = async (_q, page) => { asked++; return { items: pages[page] || [], total: 5, totalKnown: true } }
  assert.deepEqual(names(await around(ep(3), { shown: [film, ep(3)], fetch })), ['e2', 'e4'])
  assert.equal(asked, 2)
  assert.deepEqual(names(await around(ep(5), { fetch })), ['e4', null], 'the season ends: there is no next')
})

test('reading stops when the portal has no more, repeats itself, fails, or after so many pages', async () => {
  const same = async () => ({ items: [ep(1), ep(2)], total: 0, totalKnown: false })
  assert.deepEqual(names(await around(ep(2), { fetch: same })), ['e1', null])
  const failing = async () => { throw new Error('portal down') }
  assert.deepEqual(names(await around(ep(2), { fetch: failing })), [null, null])
  assert.deepEqual(names(await around(ep(2), { shown: [ep(1), ep(2)], fetch: failing })), ['e1', null], 'what was shown still counts')
  let asked = 0
  const endless = async (_q, page) => { asked++; return { items: [ep(100 + page)], total: 0, totalKnown: false } }
  await around(ep(2), { fetch: endless, maxPages: 4 })
  assert.equal(asked, 4)
})

test('a film has no neighbours and the portal is not asked', async () => {
  let asked = 0
  const fetch = async () => { asked++; return { items: [] } }
  assert.deepEqual(names(await around(film, { shown: [film, { ...film, id: 'f2' }], fetch })), [null, null])
  assert.equal(asked, 0)
})
