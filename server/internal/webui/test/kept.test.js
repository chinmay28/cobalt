import { test } from 'node:test'
import assert from 'node:assert/strict'
import { Kept } from '../app/js/kept.js'
import { ResumeBook } from '../app/js/resume.js'
import { memory } from './storage.js'

/** A server that takes what it is sent, or refuses while `down`. */
function server() {
  const s = { sent: [], down: false, held: {} }
  s.send = async (profileId, name, json) => {
    await null
    if (s.down) throw new Error('unreachable')
    s.sent.push([profileId, name, json])
    if (json === null) delete s.held[name]
    else s.held[name] = JSON.parse(json)
  }
  return s
}

test('before a portal is attached, and for keys that are no portal\'s, it is the browser\'s own storage', async () => {
  const local = memory()
  const srv = server()
  const kept = new Kept(local, srv.send)
  kept.setItem('cobalt.profile', '"p1"')
  kept.setItem('cobalt.recent.p1', '["1"]')
  assert.equal(kept.getItem('cobalt.recent.p1'), '["1"]')
  assert.equal(local.getItem('cobalt.recent.p1'), '["1"]')
  kept.attach('p1', {})
  kept.setItem('cobalt.profile', '"p2"')
  kept.setItem('cobalt.view.guide', '"grid"')
  await kept.flush()
  assert.equal(local.getItem('cobalt.profile'), '"p2"')
  assert.equal(local.getItem('cobalt.view.guide'), '"grid"', 'guide is no profile that was attached')
  assert.deepEqual(srv.sent, [])
})

test('once attached, the server\'s is what is read, and writes go there', async () => {
  const local = memory()
  local.setItem('cobalt.recent.p1', '["old"]')
  const srv = server()
  const kept = new Kept(local, srv.send)
  kept.attach('p1', { recent: ['7', '3'], 'cats-itv': { pinned: ['2'] } })
  assert.equal(kept.getItem('cobalt.recent.p1'), '["7","3"]')
  assert.equal(kept.getItem('cobalt.cats-itv.p1'), '{"pinned":["2"]}')
  assert.equal(kept.getItem('cobalt.resume.p1'), null, 'what the server does not hold is not there')
  kept.setItem('cobalt.recent.p1', '["9","7","3"]')
  assert.equal(kept.getItem('cobalt.recent.p1'), '["9","7","3"]', 'read back at once')
  kept.removeItem('cobalt.cats-itv.p1')
  assert.equal(kept.getItem('cobalt.cats-itv.p1'), null)
  await kept.flush()
  assert.deepEqual(srv.sent, [['p1', 'recent', '["9","7","3"]'], ['p1', 'cats-itv', null]])
  assert.equal(local.getItem('cobalt.recent.p1'), '["old"]', 'the browser\'s copy is left alone')
})

test('a server that keeps nothing leaves the browser\'s storage in use', async () => {
  const local = memory()
  const srv = server()
  const kept = new Kept(local, srv.send)
  kept.attach('p1', null)
  kept.setItem('cobalt.recent.p1', '["1"]')
  await kept.flush()
  assert.equal(local.getItem('cobalt.recent.p1'), '["1"]')
  assert.deepEqual(srv.sent, [])
})

test('writes in a hurry reach the server in order, the latest of each', async () => {
  const srv = server()
  const kept = new Kept(memory(), srv.send)
  kept.attach('p1', {})
  kept.setItem('cobalt.resume.p1', '[1]')
  kept.setItem('cobalt.resume.p1', '[1,2]')
  kept.setItem('cobalt.recent.p1', '["a"]')
  kept.setItem('cobalt.resume.p1', '[1,2,3]')
  await kept.flush()
  await new Promise((r) => setTimeout(r, 5))
  assert.deepEqual(srv.held, { resume: [1, 2, 3], recent: ['a'] })
  assert.equal(kept.pending.size, 0)
})

test('what the server did not take waits, and goes with the next write or the next opening', async () => {
  const srv = server()
  const kept = new Kept(memory(), srv.send)
  kept.attach('p1', {})
  srv.down = true
  await kept.setItem('cobalt.resume.p1', '[1]')
  assert.equal(kept.getItem('cobalt.resume.p1'), '[1]', 'still read here')
  assert.deepEqual(srv.held, {})
  srv.down = false
  await kept.setItem('cobalt.recent.p1', '["a"]')
  assert.deepEqual(srv.held, { resume: [1], recent: ['a'] })

  srv.down = true
  await kept.setItem('cobalt.resume.p1', '[1,2]')
  await kept.removeItem('cobalt.recent.p1')
  srv.down = false
  // Opened again: the server's answer is older than what never reached it.
  kept.attach('p1', { resume: [1], recent: ['a'] })
  assert.equal(kept.getItem('cobalt.resume.p1'), '[1,2]')
  assert.equal(kept.getItem('cobalt.recent.p1'), null)
  await kept.flush()
  await new Promise((r) => setTimeout(r, 5))
  assert.deepEqual(srv.held, { resume: [1, 2] })
})

test('two portals are kept apart', async () => {
  const srv = server()
  const kept = new Kept(memory(), srv.send)
  kept.attach('p1', { recent: ['1'] })
  kept.attach('p2', { recent: ['2'] })
  assert.equal(kept.getItem('cobalt.recent.p1'), '["1"]')
  assert.equal(kept.getItem('cobalt.recent.p2'), '["2"]')
  kept.setItem('cobalt.recent.p2', '["3"]')
  await kept.flush()
  assert.deepEqual(srv.sent, [['p2', 'recent', '["3"]']])
})

test('the resume book works through it', async () => {
  const srv = server()
  const kept = new Kept(memory(), srv.send)
  const book = new ResumeBook(kept)
  kept.attach('p1', {})
  book.left('p1', { id: 'f1', name: 'A film' }, 600_000, 6_000_000, 'Video club', 1000)
  assert.equal(book.position('p1', 'f1'), 600_000)
  await kept.flush()
  assert.equal(srv.held.resume.length, 1)
  // Another screen opens the portal and finds it.
  const other = new Kept(memory(), server().send)
  other.attach('p1', srv.held)
  assert.equal(new ResumeBook(other).position('p1', 'f1'), 600_000)
})
