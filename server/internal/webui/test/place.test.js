import { test } from 'node:test'
import assert from 'node:assert/strict'
import { FOLDER, SHARE, draftOf, isSet, kindOf, placeLine, request, savedLine } from '../app/js/place.js'

const share = { configured: true, kind: 'share', url: 'http://sand.local:8080/dav/', user: 'me', folder: 'Cobalt', hasPassword: true }
const folder = { configured: true, kind: 'folder', path: '/mnt/nas/Cobalt' }

test('what is kept is a share unless it says it is a folder', () => {
  assert.equal(kindOf(share), SHARE)
  assert.equal(kindOf(folder), FOLDER)
  // An older server says no kind; one from the future might say another.
  assert.equal(kindOf({ configured: true, url: 'http://sand/dav/' }), SHARE)
  assert.equal(kindOf({ configured: true, kind: 'tape' }), SHARE)
  assert.equal(kindOf(null), SHARE)
})

test('there is somewhere to save once the server says so', () => {
  assert.ok(isSet(share))
  assert.ok(isSet(folder))
  assert.ok(!isSet({ configured: false, url: '' }))
  assert.ok(!isSet(null))
  // Asked of a server that failed to answer, the page makes do with what it has.
  assert.ok(!isSet({ url: '' }))
  assert.ok(isSet({ url: 'http://sand/dav/' }))
})

test('a place in a line', () => {
  assert.equal(placeLine(share), 'http://sand.local:8080/dav/Cobalt')
  assert.equal(placeLine({ ...share, folder: '' }), 'http://sand.local:8080/dav/')
  assert.equal(placeLine(folder), '/mnt/nas/Cobalt')
  assert.equal(placeLine({ configured: false }), '')
})

test('a form starts from what is kept, and never from a password', () => {
  assert.deepEqual(draftOf(share), { kind: SHARE, path: '', url: share.url, user: 'me', password: '', folder: 'Cobalt' })
  assert.deepEqual(draftOf(folder), { kind: FOLDER, path: '/mnt/nas/Cobalt', url: '', user: '', password: '', folder: '' })
  assert.deepEqual(draftOf(null), { kind: SHARE, path: '', url: '', user: '', password: '', folder: '' })
})

test('the server is sent only what the kind of place has', () => {
  const draft = { kind: FOLDER, path: ' /mnt/nas/Cobalt ', url: 'http://sand/dav/', user: 'me', password: 'left over', folder: 'x' }
  assert.deepEqual(request(draft), { kind: FOLDER, path: '/mnt/nas/Cobalt' })
  assert.deepEqual(request({ ...draft, kind: SHARE, password: ' as typed ' }),
    { kind: SHARE, url: 'http://sand/dav/', user: 'me', password: ' as typed ', folder: 'x' })
})

test('what is said once a place is kept', () => {
  assert.match(savedLine(folder), /written to the folder/)
  assert.match(savedLine({ ...share, whole: true }), /begins again/)
  assert.equal(savedLine(share), 'Saved. The share answered and took a test file.')
})
