import { test } from 'node:test'
import assert from 'node:assert/strict'
import { Action, actionOf, fieldKeeps } from '../app/js/keys.js'

const key = (k, more = {}) => ({ key: k, ...more })

test('arrows, OK and Back, by name', () => {
  assert.deepEqual(actionOf(key('ArrowUp')), { action: Action.UP })
  assert.deepEqual(actionOf(key('ArrowLeft')), { action: Action.LEFT })
  assert.deepEqual(actionOf(key('Enter')), { action: Action.SELECT })
  assert.deepEqual(actionOf(key('Escape')), { action: Action.BACK })
  assert.deepEqual(actionOf(key('Backspace')), { action: Action.BACK })
  assert.deepEqual(actionOf(key('GoBack')), { action: Action.BACK })
})

test('a remote that says only a number', () => {
  for (const [code, action] of [[38, Action.UP], [40, Action.DOWN], [37, Action.LEFT], [39, Action.RIGHT], [13, Action.SELECT],
    [27, Action.BACK], [8, Action.BACK], [179, Action.PLAY_PAUSE], [227, Action.REWIND], [228, Action.FAST_FORWARD]]) {
    assert.deepEqual(actionOf({ keyCode: code }), { action }, `keyCode ${code}`)
    assert.deepEqual(actionOf({ key: 'Unidentified', keyCode: code }), { action }, `Unidentified, keyCode ${code}`)
  }
})

test('number keys carry their digit, from the top row or the number pad', () => {
  assert.deepEqual(actionOf(key('7')), { action: Action.DIGIT, digit: 7 })
  assert.deepEqual(actionOf(key('0')), { action: Action.DIGIT, digit: 0 })
  assert.deepEqual(actionOf({ keyCode: 53 }), { action: Action.DIGIT, digit: 5 })
  assert.deepEqual(actionOf({ keyCode: 105 }), { action: Action.DIGIT, digit: 9 })
})

test('the buttons a remote has, and the letters a keyboard has for them', () => {
  assert.deepEqual(actionOf(key('ChannelUp')), { action: Action.CHANNEL_UP })
  assert.deepEqual(actionOf(key('PageDown')), { action: Action.CHANNEL_DOWN })
  assert.deepEqual(actionOf(key('MediaPlayPause')), { action: Action.PLAY_PAUSE })
  assert.deepEqual(actionOf(key(' ')), { action: Action.PLAY_PAUSE })
  assert.deepEqual(actionOf(key('ContextMenu')), { action: Action.MENU })
  assert.deepEqual(actionOf(key('m')), { action: Action.MENU })
  assert.deepEqual(actionOf(key('G')), { action: Action.GUIDE })
  assert.deepEqual(actionOf(key('l')), { action: Action.LAST_CHANNEL })
  assert.deepEqual(actionOf(key('i')), { action: Action.INFO })
})

test('keys that mean nothing here are left alone', () => {
  assert.equal(actionOf(key('a')), null)
  assert.equal(actionOf(key('Tab')), null)
  assert.equal(actionOf(key('F5')), null)
  assert.equal(actionOf({ keyCode: 9 }), null)
})

test('with Ctrl, Alt or Meta held, the key is the browser\'s', () => {
  assert.equal(actionOf(key('l', { ctrlKey: true })), null)
  assert.equal(actionOf(key('ArrowLeft', { altKey: true })), null)
  assert.equal(actionOf(key('m', { metaKey: true })), null)
})

test('a text field keeps what types and moves the caret, and gives up Up, Down and Escape', () => {
  const keeps = (k) => fieldKeeps(key(k), actionOf(key(k)).action)
  assert.equal(keeps('ArrowLeft'), true)
  assert.equal(keeps('ArrowRight'), true)
  assert.equal(keeps('Backspace'), true)
  assert.equal(keeps('5'), true)
  assert.equal(keeps('m'), true)
  assert.equal(keeps(' '), true)
  assert.equal(keeps('Enter'), true)
  assert.equal(keeps('ArrowUp'), false)
  assert.equal(keeps('ArrowDown'), false)
  assert.equal(keeps('Escape'), false)
})
