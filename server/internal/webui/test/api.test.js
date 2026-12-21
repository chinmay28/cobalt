import { test } from 'node:test'
import assert from 'node:assert/strict'
import { Api, ApiError } from '../app/js/api.js'

/** A stand-in for fetch: answers each request from `answer(path, init)`, and keeps what was asked. */
function fake(answer) {
  const asked = []
  const fetcher = async (path, init) => {
    asked.push({ path, ...init })
    const got = await answer(path, init)
    const body = got.body === undefined ? '' : JSON.stringify(got.body)
    return new Response(got.status === 204 ? null : got.raw ?? body, { status: got.status })
  }
  return { api: new Api(fetcher), asked }
}

test('an answer is its JSON', async () => {
  const { api, asked } = fake(() => ({ status: 200, body: { name: 'Cobalt TV' } }))
  assert.deepEqual(await api.info(), { name: 'Cobalt TV' })
  assert.equal(asked[0].path, '/api/info')
  assert.equal(asked[0].method, 'GET')
  assert.equal(asked[0].body, undefined)
  assert.equal(asked[0].credentials, 'same-origin')
})

test('an answer with nothing in it is undefined', async () => {
  const { api } = fake(() => ({ status: 204 }))
  assert.equal(await api.ping('p1'), undefined)
})

test('what is sent is JSON, and says so', async () => {
  const { api, asked } = fake(() => ({ status: 201, body: { id: 'p1' } }))
  await api.createProfile({ name: 'Home', portalUrl: 'http://x/c/', mac: '00:1A:79:00:00:01' })
  assert.equal(asked[0].method, 'POST')
  assert.equal(asked[0].headers['Content-Type'], 'application/json')
  assert.deepEqual(JSON.parse(asked[0].body), { name: 'Home', portalUrl: 'http://x/c/', mac: '00:1A:79:00:00:01' })
})

test('the paths, with what goes in them made safe', async () => {
  const { api, asked } = fake(() => ({ status: 200, body: [] }))
  await api.live('a/b', true)
  await api.epgNow('p', '10&x=1')
  await api.epgDay('p', '10', '2026-12-21')
  await api.epgGrid('p', 4)
  await api.categories('p', 'vod')
  await api.items('p', { section: 'vod', category: '*' }, 2)
  await api.play('p', { channel: '101' })
  await api.setFavourites('p', ['1', '2'])
  await api.updateProfile('p', { name: 'x' })
  await api.deleteProfile('p')
  assert.deepEqual(asked.map((a) => `${a.method} ${a.path}`), [
    'GET /api/profiles/a%2Fb/live?refresh=1',
    'GET /api/profiles/p/epg/now?ch=10%26x%3D1',
    'GET /api/profiles/p/epg/day?ch=10&date=2026-12-21',
    'GET /api/profiles/p/epg/grid?hours=4',
    'GET /api/profiles/p/library/vod/categories',
    'POST /api/profiles/p/library/items',
    'POST /api/profiles/p/play',
    'PUT /api/profiles/p/favourites',
    'PUT /api/profiles/p',
    'DELETE /api/profiles/p',
  ])
  assert.deepEqual(JSON.parse(asked[5].body), { query: { section: 'vod', category: '*' }, page: 2 })
  assert.deepEqual(JSON.parse(asked[7].body), { ids: ['1', '2'] })
})

test('a failure carries the server\'s code and everything it said', async () => {
  const { api } = fake(() => ({
    status: 502,
    body: { error: 'portal: http 503', code: 'PORTAL_HTTP', status: 503, detail: 'Service Unavailable' },
  }))
  await assert.rejects(api.open('p'), (error) => {
    assert.ok(error instanceof ApiError)
    assert.equal(error.code, 'PORTAL_HTTP')
    assert.equal(error.message, 'portal: http 503')
    assert.equal(error.http, 502)
    assert.equal(error.status, 503)
    assert.equal(error.detail, 'Service Unavailable')
    return true
  })
})

test('a profile that is not valid says which fields', async () => {
  const { api } = fake(() => ({ status: 422, body: { error: 'the profile is not valid', code: 'INVALID_PROFILE', fields: { mac: 'invalid_mac' } } }))
  await assert.rejects(api.createProfile({}), (error) => {
    assert.deepEqual(error.fields, { mac: 'invalid_mac' })
    return true
  })
})

test('a failure that is not the server\'s JSON still has a code', async () => {
  const { api } = fake(() => ({ status: 504, raw: '<html>Gateway Timeout</html>' }))
  await assert.rejects(api.info(), (error) => {
    assert.equal(error.code, 'HTTP')
    assert.equal(error.http, 504)
    assert.equal(error.message, 'HTTP 504')
    return true
  })
})

test('a server that does not answer is UNREACHABLE', async () => {
  const api = new Api(async () => {
    throw new TypeError('Failed to fetch')
  })
  await assert.rejects(api.info(), (error) => error instanceof ApiError && error.code === 'UNREACHABLE' && error.http === 0)
})

test('a question the page stopped waiting for is ABORTED', async () => {
  const abort = new AbortController()
  const api = new Api((_path, init) => new Promise((_resolve, reject) => {
    init.signal.addEventListener('abort', () => reject(new DOMException('aborted', 'AbortError')))
  }))
  const waiting = api.info(abort.signal)
  abort.abort()
  await assert.rejects(waiting, (error) => error.code === 'ABORTED')
})

test('giving a stream back never fails', async () => {
  const { api, asked } = fake(() => ({ status: 500, body: { error: 'x', code: 'INTERNAL' } }))
  await api.release('abc')
  assert.equal(`${asked[0].method} ${asked[0].path}`, 'DELETE /api/streams/abc')
  await new Api(async () => {
    throw new TypeError('Failed to fetch')
  }).release('abc')
})
