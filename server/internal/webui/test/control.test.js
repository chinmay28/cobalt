import { test } from 'node:test'
import assert from 'node:assert/strict'
import { LIVE, ruleFor, withRule, toggled, elsewhere, narrows, ago, primacy, metrics, standingLine, played, byDay } from '../app/js/control.js'

const kids = { id: 'p1', name: 'Kids', rules: [
  { portal: 'tv.example', portalName: 'Ours', section: LIVE, categories: [{ id: '4', title: 'Kids' }] },
  { portal: 'tv.example', portalName: 'Ours', section: 'vod', categories: [] },
  { portal: 'far.example', portalName: 'Theirs', section: 'series', categories: [{ id: '1', title: 'A' }, { id: '2', title: 'B' }] },
] }

test('a rule is found by its portal and its section', () => {
  assert.equal(ruleFor(kids, 'tv.example', LIVE).categories[0].id, '4')
  assert.equal(ruleFor(kids, 'tv.example', 'series'), null)
  assert.equal(ruleFor(kids, 'other.example', LIVE), null)
  assert.equal(ruleFor(null, 'tv.example', LIVE), null)
  assert.equal(ruleFor({ name: 'new' }, 'tv.example', LIVE), null)
})

test('narrowing a section leaves the rest of the policy, and the policy given, as they were', () => {
  const next = withRule(kids, 'tv.example', 'Ours', LIVE, [{ id: '5', title: 'Music', count: 3 }])
  assert.deepEqual(next.rules[0], { portal: 'tv.example', portalName: 'Ours', section: LIVE, categories: [{ id: '5', title: 'Music' }] })
  assert.equal(next.rules.length, 3)
  assert.equal(kids.rules[0].categories[0].id, '4')
  const added = withRule(kids, 'tv.example', 'Ours', 'series', [])
  assert.equal(added.rules.length, 4)
  assert.deepEqual(added.rules[3].categories, [])
  const lifted = withRule(kids, 'tv.example', 'Ours', 'vod', null)
  assert.deepEqual(lifted.rules.map((r) => r.section), [LIVE, 'series'])
  assert.deepEqual(withRule({ name: 'new' }, 'tv.example', 'Ours', LIVE, []).rules.length, 1)
})

test('a category is put in or taken out', () => {
  const one = toggled([], { id: '4', title: 'Kids', count: 9 })
  assert.deepEqual(one, [{ id: '4', title: 'Kids' }])
  assert.deepEqual(toggled(one, { id: '4', title: 'Kids' }), [])
  assert.deepEqual(toggled(one, { id: '5', title: 'Music' }).map((c) => c.id), ['4', '5'])
})

test('rules for portals this server does not have are told apart', () => {
  assert.deepEqual(elsewhere(kids, ['tv.example']).map((r) => r.portalName), ['Theirs'])
  assert.deepEqual(elsewhere(null, []), [])
})

test('what a policy narrows, in a line', () => {
  assert.equal(narrows(kids, { vod: 'Video club', series: 'Series' }), 'Live TV to 1 category · Video club to nothing · Series to 2 categories')
  assert.equal(narrows({ rules: [] }), 'Narrows nothing yet.')
})

const now = Date.parse('2026-12-20T12:00:00Z')

test('how long ago', () => {
  assert.equal(ago('', now), 'never')
  assert.equal(ago('2026-12-20T01:00:00Z', now), 'today')
  assert.equal(ago('2026-12-19T11:00:00Z', now), 'yesterday')
  assert.equal(ago('2026-12-10T12:00:00Z', now), '10 days ago')
  assert.equal(ago('2026-06-20T12:00:00Z', now), '6 months ago')
})

test('who is the primary, and whether its place can be taken', () => {
  const none = primacy({ primary: null, isPrimary: false, canClaim: true }, now)
  assert.equal(none.title, 'Nobody is the primary client yet')
  assert.match(none.body, /every client can/)
  assert.equal(none.canClaim, true)
  const mine = primacy({ primary: { name: 'Here' }, isPrimary: true, canClaim: false }, now)
  assert.equal(mine.title, 'This is the primary client')
  assert.equal(mine.canClaim, false)
  const held = primacy({ primary: { name: 'Living room', accessed: '2026-12-18T12:00:00Z', heldUntil: '2026-12-25T12:00:00Z' }, isPrimary: false, canClaim: false }, now)
  assert.equal(held.title, 'Living room is the primary client')
  assert.match(held.body, /2 days ago/)
  assert.match(held.body, /5 days from now/)
  assert.equal(held.canClaim, false)
  const lapsed = primacy({ primary: { name: 'Living room', accessed: '2026-12-01T12:00:00Z', heldUntil: '2026-12-08T12:00:00Z' }, isPrimary: false, canClaim: true }, now)
  assert.equal(lapsed.canClaim, true)
  assert.match(lapsed.body, /can take its place/)
  // One that took the part and has watched nothing holds nothing.
  const idle = primacy({ primary: { name: 'Living room', since: '2026-12-20T11:00:00Z' }, isPrimary: false, canClaim: true }, now)
  assert.match(idle.body, /watched nothing yet/)
})

test('what the primary sees of a client', () => {
  const when = (iso) => iso.slice(0, 16)
  assert.deepEqual(metrics({ accessed: '2026-12-18T12:00:00Z', seen: '2026-12-20T11:00:00Z', since: '2026-06-20T12:00:00Z' }, now, when), [
    ['Last accessed', '2026-12-18T12:00 (2 days ago)'],
    ['Last seen', '2026-12-20T11:00 (today)'],
    ['First seen', '2026-06-20T12:00 (6 months ago)'],
  ])
  assert.deepEqual(metrics({ primary: true, since: '2026-12-20T11:00:00Z' }, now, when)[0], ['Last accessed', 'Never'])
  assert.match(metrics({ primary: true }, now, when)[3][1], /taken now/)
  assert.equal(metrics({ primary: true, accessed: '2026-12-18T12:00:00Z' }, now, when)[3][1], 'Its place can be taken from 2026-12-25T12:00, if it watches nothing more')
})

test('how this client stands, for the settings', () => {
  assert.equal(standingLine(null), '')
  assert.equal(standingLine({ standing: null }), '')
  assert.equal(standingLine({ standing: { isPrimary: true, policy: null } }), 'This is the primary client. Nothing is narrowed here.')
  assert.equal(standingLine({ standing: { isPrimary: false, primary: { name: 'Living room' }, policy: { name: 'Kids' } } }),
    'Living room is the primary client. Lists and searches are narrowed by “Kids”.')
  assert.match(standingLine({ standing: { isPrimary: false, primary: null, policy: null } }), /^Nobody is the primary client yet, so every client is in charge\./)
})

test('what was watched, for a row', () => {
  assert.deepEqual(played({ kind: 'channel', title: 'News 24', category: 'News', portal: 'Ours' }), { title: 'News 24', under: 'Channel · News · Ours' })
  assert.deepEqual(played({ kind: 'episode', title: 'Episode 3', under: 'Harbour Lights · Season 1' }), { title: 'Episode 3', under: 'Episode · Harbour Lights · Season 1' })
  assert.deepEqual(played({ kind: 'opera', title: 'X' }), { title: 'X', under: 'opera' })
})

test('what was watched is headed by its day', () => {
  const rows = byDay([{ at: '2026-12-20T10:00:00Z' }, { at: '2026-12-20T09:00:00Z' }, { at: '2026-12-19T09:00:00Z' }], (iso) => iso.slice(0, 10))
  assert.deepEqual(rows.map((r) => r.day || 'entry'), ['2026-12-20', 'entry', 'entry', '2026-12-19', 'entry'])
})
