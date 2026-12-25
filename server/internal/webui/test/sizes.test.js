import { test } from 'node:test'
import assert from 'node:assert/strict'
import { bytes, speed, left, minutes, summary, progressLine, isActive, forAll, clears } from '../app/js/sizes.js'

test('bytes to three figures', () => {
  assert.equal(bytes(0), '0 B')
  assert.equal(bytes(-5), '0 B')
  assert.equal(bytes(999), '999 B')
  assert.equal(bytes(1024), '1.00 KB')
  assert.equal(bytes(1536), '1.50 KB')
  assert.equal(bytes(15 * 1024 * 1024), '15.0 MB')
  assert.equal(bytes(150 * 1024 * 1024), '150 MB')
  assert.equal(bytes(1.4 * 1024 ** 3), '1.40 GB')
  assert.equal(speed(3.2 * 1024 * 1024), '3.20 MB/s')
})

test('what is left, in words', () => {
  assert.equal(left(0), '0 s')
  assert.equal(left(45_000), '45 s')
  assert.equal(left(12 * 60_000), '12 min')
  assert.equal(left(125 * 60_000), '2 h 5 min')
  assert.equal(left(120 * 60_000), '2 h')
  assert.equal(left(-5), '0 s')
  assert.equal(minutes(30), '30 min')
  assert.equal(minutes(90), '1 h 30 min')
})

const job = (more) => ({ kind: 'file', state: 'running', bytes: 0, total: -1, rate: 0, ...more })

test('the list in a line, leaving out what there is none of', () => {
  assert.equal(summary([]), 'Nothing under way')
  assert.equal(summary([job({ state: 'done' }), job({ state: 'done' })]), '2 saved')
  assert.equal(summary([
    job({ rate: 1024 * 1024 }), job({ state: 'storing' }), job({ state: 'queued' }), job({ state: 'failed' }), job({ state: 'cancelled' }),
  ]), '2 under way at 1.00 MB/s · 1 waiting · 1 failed')
  assert.equal(summary([job({ state: 'paused' }), job({ state: 'paused' }), job({ state: 'done' })]), '2 paused · 1 saved')
})

test('a job in a line', () => {
  const MB = 1024 * 1024
  assert.equal(progressLine(job({ state: 'queued' }), 0), 'Waiting')
  assert.equal(progressLine(job({ state: 'queued', bytes: 5 * MB }), 0), 'Waiting · 5.00 MB sent so far')
  assert.equal(progressLine(job({ bytes: 50 * MB, total: 200 * MB, rate: 5 * MB }), 0), '50.0 MB of 200 MB · 5.00 MB/s · 30 s left')
  assert.equal(progressLine(job({ bytes: 50 * MB, total: 200 * MB }), 0), '50.0 MB of 200 MB · starting…')
  assert.equal(progressLine(job({ bytes: 50 * MB, rate: MB }), 0), '50.0 MB · 1.00 MB/s')
  assert.equal(progressLine(job({ state: 'storing' }), 0), 'SAND is storing it…')
  assert.equal(progressLine(job({ state: 'paused' }), 0), 'Paused')
  assert.equal(progressLine(job({ state: 'paused', bytes: 5 * MB }), 0), 'Paused · 5.00 MB sent so far')
  assert.equal(progressLine(job({ state: 'done', bytes: 3 * MB }), 0), 'Saved · 3.00 MB')
  assert.equal(progressLine(job({ state: 'done', kind: 'live', bytes: 3 * MB }), 0), 'Recorded · 3.00 MB')
  assert.equal(progressLine(job({ state: 'failed', error: 'SAND is full' }), 0), 'SAND is full')
  assert.equal(progressLine(job({ state: 'failed' }), 0), 'It could not be saved')
  const ends = '2026-12-21T21:00:00Z'
  assert.equal(progressLine(job({ kind: 'live', bytes: 10 * MB, rate: MB, endsAt: ends }), Date.parse(ends) - 20 * 60_000), '10.0 MB saved · 20 min left · 1.00 MB/s')
})

test('what is still to do', () => {
  assert.ok(isActive(job({ state: 'queued' })))
  assert.ok(isActive(job({ state: 'storing' })))
  assert.ok(!isActive(job({ state: 'done' })))
  assert.ok(!isActive(job({ state: 'failed' })))
  assert.ok(!isActive(job({ state: 'paused' })))
})

test('what there is to clear', () => {
  assert.deepEqual(clears([]), { finished: false, failed: false })
  // What is waiting, under way or paused is not for clearing.
  assert.deepEqual(clears([job({ state: 'running' }), job({ state: 'queued' }), job({ state: 'paused' })]), { finished: false, failed: false })
  assert.deepEqual(clears([job({ state: 'done' })]), { finished: true, failed: false })
  assert.deepEqual(clears([job({ state: 'cancelled' })]), { finished: true, failed: false })
  // A failure that may be tried again stays at Clear finished, and goes with Clear failed.
  assert.deepEqual(clears([job({ state: 'failed', retryable: true })]), { finished: false, failed: true })
  // One that may not goes with either.
  assert.deepEqual(clears([job({ state: 'failed', retryable: false })]), { finished: true, failed: true })
})

test('what can be done to the whole list', () => {
  assert.deepEqual(forAll([]), { pause: false, resume: false, cancel: false })
  // Files waiting or under way can be paused or cancelled.
  assert.deepEqual(forAll([job({ state: 'running' }), job({ state: 'queued' })]), { pause: true, resume: false, cancel: true })
  assert.deepEqual(forAll([job({ state: 'storing' })]), { pause: true, resume: false, cancel: true })
  // Paused ones can be resumed, or cancelled all the same.
  assert.deepEqual(forAll([job({ state: 'paused' })]), { pause: false, resume: true, cancel: true })
  assert.deepEqual(forAll([job({ state: 'paused' }), job({ state: 'queued' })]), { pause: true, resume: true, cancel: true })
  // What is over is not counted, and nor is a recording: it is not a download.
  assert.deepEqual(
    forAll([job({ state: 'done' }), job({ state: 'failed' }), job({ state: 'cancelled' }), job({ kind: 'live' }), job({ kind: 'live', state: 'queued' })]),
    { pause: false, resume: false, cancel: false },
  )
})
