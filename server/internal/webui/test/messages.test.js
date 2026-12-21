import { test } from 'node:test'
import assert from 'node:assert/strict'
import { problem, playbackProblem, fieldProblem } from '../app/js/messages.js'
import { ApiError } from '../app/js/api.js'

test('every kind of portal failure has its own headline', () => {
  const titles = {
    PORTAL_PORTAL_NOT_FOUND: 'No portal at this address',
    PORTAL_MAC_NOT_REGISTERED: 'This MAC address isn’t registered',
    PORTAL_ACCOUNT_EXPIRED: 'Your subscription has expired',
    PORTAL_DEVICE_MISMATCH: 'This MAC is registered to another box',
    PORTAL_NOT_OFFERED: 'Nothing here on this portal',
    PORTAL_NO_STREAM: 'Nothing to play here right now',
    PORTAL_TOO_MANY_CONNECTIONS: 'Too many screens',
    PORTAL_HTTP: 'The portal answered with an error',
    PORTAL_NETWORK: 'Can’t reach the portal',
    PORTAL_MALFORMED: 'The portal sent something unexpected',
  }
  for (const [code, title] of Object.entries(titles)) {
    const message = problem(new ApiError(code, 'x'))
    assert.equal(message.title, title, code)
    assert.ok(message.body.length > 20, code)
    assert.doesNotMatch(message.body, /undefined|null|\[object/, code)
  }
  assert.equal(new Set(Object.values(titles)).size, Object.keys(titles).length)
})

test('the messages that name things name them', () => {
  assert.match(problem(new ApiError('PORTAL_PORTAL_NOT_FOUND'), 'tv.example.com').body, /Nothing at tv\.example\.com answered/)
  assert.match(problem(new ApiError('PORTAL_PORTAL_NOT_FOUND')).body, /Nothing at this address answered/)
  assert.match(problem(new ApiError('PORTAL_HTTP', 'x', { status: 503 })).body, /HTTP 503/)
  assert.match(problem(new ApiError('STREAM_REFUSED', 'x', { status: 403 })).body, /HTTP 403/)
  assert.match(problem(new ApiError('PORTAL_NO_STREAM', 'x', { detail: 'nothing_to_play' })).body, /it said “nothing_to_play”/)
  assert.doesNotMatch(problem(new ApiError('PORTAL_NO_STREAM')).body, /it said/)
})

test('the portal\'s own words are quoted only so far', () => {
  const long = 'x'.repeat(500)
  const body = problem(new ApiError('PORTAL_DEVICE_MISMATCH', 'x', { detail: long })).body
  assert.ok(body.includes('x'.repeat(80)))
  assert.ok(!body.includes('x'.repeat(81)))
})

test('the server itself not answering is told apart from the portal not answering', () => {
  assert.equal(problem(new ApiError('UNREACHABLE')).title, 'Can’t reach Cobalt')
  assert.notEqual(problem(new ApiError('UNREACHABLE')).body, problem(new ApiError('PORTAL_NETWORK')).body)
})

test('anything else still says something', () => {
  assert.deepEqual(problem(new ApiError('INTERNAL', 'something went wrong on the server')), {
    title: 'Something went wrong', body: 'something went wrong on the server.',
  })
  assert.equal(problem(null).title, 'Something went wrong')
})

test('why a channel will not play, and why a film will not', () => {
  assert.equal(playbackProblem(new ApiError('PORTAL_NETWORK')).title, 'This channel won’t play')
  assert.equal(playbackProblem(new ApiError('PORTAL_NETWORK'), false).title, 'This won’t play')
  assert.equal(playbackProblem(new ApiError('PORTAL_NETWORK')).body, problem(new ApiError('PORTAL_NETWORK')).body)
  // These two say it better under their own headline.
  assert.equal(playbackProblem(new ApiError('PORTAL_TOO_MANY_CONNECTIONS')).title, 'Too many screens')
  assert.equal(playbackProblem(new ApiError('PORTAL_NO_STREAM'), false).title, 'Nothing to play here right now')
})

test('the player\'s own complaint', () => {
  const live = playbackProblem({ player: 'The stream stalled' }, true)
  assert.equal(live.title, 'This channel won’t play')
  assert.equal(live.body, 'The stream stalled. The portal may have it off the air.')
  assert.match(playbackProblem({ player: 'The stream could not be decoded' }, false).body, /may not play its format/)
})

test('what is wrong with a field', () => {
  assert.equal(fieldProblem('required'), 'Required')
  assert.equal(fieldProblem('invalid_url'), 'Not a web address — try http://portal.example.com/c/')
  assert.equal(fieldProblem('invalid_mac'), 'Twelve hex digits, like 00:1A:79:12:34:56')
  assert.equal(fieldProblem('too_long'), 'Too long')
  assert.equal(fieldProblem('something_new'), 'Not valid')
})
