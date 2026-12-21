import { test } from 'node:test'
import assert from 'node:assert/strict'
import { formatMac, pushHex, rubOut, isWholeMac, MAG_PREFIX } from '../app/js/mac.js'

test('whatever is typed or pasted becomes pairs with colons', () => {
  assert.equal(formatMac(''), '')
  assert.equal(formatMac('0'), '0')
  assert.equal(formatMac('00'), '00:')
  assert.equal(formatMac('001a79'), '00:1A:79:')
  assert.equal(formatMac('00-1a-79-ab-cd-ef'), '00:1A:79:AB:CD:EF')
  assert.equal(formatMac('  00:1A:79:AB:CD:EF  '), '00:1A:79:AB:CD:EF')
  assert.equal(formatMac('001a79abcdef0123'), '00:1A:79:AB:CD:EF', 'twelve digits and no more')
  assert.equal(formatMac('zz:1g'), '1')
  assert.equal(formatMac(MAG_PREFIX), MAG_PREFIX)
})

test('a hex keypad adds a digit at a time', () => {
  let mac = ''
  for (const key of '001a79abcdef') mac = pushHex(mac, key)
  assert.equal(mac, '00:1A:79:AB:CD:EF')
  assert.equal(pushHex(mac, '1'), mac, 'a thirteenth changes nothing')
  assert.equal(pushHex('00:', 'g'), '00:')
  assert.equal(pushHex('00:', 'ab'), '00:')
})

test('rubbing out takes the last digit, and the colon it leaves dangling', () => {
  assert.equal(rubOut('00:1A:79:AB:CD:EF'), '00:1A:79:AB:CD:E')
  assert.equal(rubOut('00:1A:'), '00:1')
  assert.equal(rubOut('00:1'), '00:')
  assert.equal(rubOut('0'), '')
  assert.equal(rubOut(''), '')
})

test('whole only with all twelve', () => {
  assert.ok(isWholeMac('00:1A:79:AB:CD:EF'))
  assert.ok(isWholeMac('001a79abcdef'))
  assert.ok(!isWholeMac('00:1A:79:AB:CD:E'))
  assert.ok(!isWholeMac(''))
})
