import { test } from 'node:test'
import assert from 'node:assert/strict'
import { capabilities, engineFor, wantsHls } from '../app/js/engine.js'

const video = (answer) => ({ canPlayType: () => answer })
function MediaSource() {}
function ManagedMediaSource() {}

const chrome = capabilities({ MediaSource, navigator: { vendor: 'Google Inc.' } }, video(''))
const firefox = capabilities({ MediaSource, navigator: { vendor: '' } }, video(''))
const iphone16 = capabilities({ navigator: { vendor: 'Apple Computer, Inc.' } }, video('maybe'))
const iphone17 = capabilities({ ManagedMediaSource, navigator: { vendor: 'Apple Computer, Inc.' } }, video('maybe'))
const macSafari = capabilities({ MediaSource, ManagedMediaSource, navigator: { vendor: 'Apple Computer, Inc.' } }, video('maybe'))
const chromeWithHls = capabilities({ MediaSource, navigator: { vendor: 'Google Inc.' } }, video('maybe'))
const nothing = capabilities({ navigator: {} }, video(''))

test('what a browser can do is read from its window and a video', () => {
  assert.deepEqual(chrome, { mediaSource: true, managedMediaSource: false, nativeHls: false, apple: false })
  assert.deepEqual(iphone17, { mediaSource: false, managedMediaSource: true, nativeHls: true, apple: true })
  assert.deepEqual(capabilities({}, null), { mediaSource: false, managedMediaSource: false, nativeHls: false, apple: false })
})

test('an iPhone plays HLS itself and asks for channels as HLS', () => {
  for (const caps of [iphone16, iphone17]) {
    assert.equal(engineFor('hls', caps), 'native')
    assert.equal(engineFor('mpegts', caps), null, 'no raw transport streams on an iPhone')
    assert.equal(engineFor('file', caps), 'direct')
    assert.ok(wantsHls(caps))
  }
})

test('Safari on a Mac is given HLS too, so that AirPlay and Dolby sound work', () => {
  assert.equal(engineFor('hls', macSafari), 'native')
  assert.ok(wantsHls(macSafari))
  assert.equal(engineFor('mpegts', macSafari), 'mpegts', 'though it could play one if handed it')
})

test('Chrome and Firefox use the libraries, and take channels as they come', () => {
  for (const caps of [chrome, firefox, chromeWithHls]) {
    assert.equal(engineFor('hls', caps), 'hlsjs')
    assert.equal(engineFor('mpegts', caps), 'mpegts')
    assert.equal(engineFor('file', caps), 'direct')
    assert.ok(!wantsHls(caps))
  }
})

test('a browser with neither can only play files', () => {
  assert.equal(engineFor('hls', nothing), null)
  assert.equal(engineFor('mpegts', nothing), null)
  assert.equal(engineFor('file', nothing), 'direct')
  assert.ok(!wantsHls(nothing))
})

test('a browser with HLS built in and nothing else uses it', () => {
  const tv = capabilities({ navigator: { vendor: 'Some TV' } }, video('probably'))
  assert.equal(engineFor('hls', tv), 'native')
  assert.ok(wantsHls(tv))
})
