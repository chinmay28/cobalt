import { test } from 'node:test'
import assert from 'node:assert/strict'
import { addCommand, copy, stage, summary, target, verdict } from '../app/js/vps.js'

const at = (more) => ({ target: { host: '203.0.113.7' }, publicKey: 'k', ready: false, on: false, ...more })

test('the screen follows how the VPS stands', () => {
  assert.equal(stage(at({ publicKey: '' })), 'aim')
  assert.equal(stage(at({})), 'key')
  assert.equal(stage(at({ setup: { phase: 'running' } })), 'running')
  assert.equal(stage(at({ setup: { phase: 'asking' } })), 'asking')
  assert.equal(stage(at({ setup: { phase: 'failed' } })), 'failed')
  assert.equal(stage(at({ ready: true, on: true, setup: { phase: 'done' } })), 'on')
  assert.equal(stage(at({ ready: true })), 'off')
})

test('what was asked for shows, but not over a setup under way', () => {
  assert.equal(stage(at({ ready: true, on: true }), 'key'), 'key')
  assert.equal(stage(at({ setup: { phase: 'failed' } }), 'aim'), 'aim')
  assert.equal(stage(at({ setup: { phase: 'running' } }), 'key'), 'running')
})

test('a line for the settings', () => {
  assert.equal(summary(at({})), '')
  assert.match(summary(at({ setup: { phase: 'running', percent: 42 } })), /42%/)
  assert.match(summary(at({ ready: true, on: true, tunnel: { up: true } })), /goes by 203\.0\.113\.7/)
  assert.match(summary(at({ ready: true, on: true, tunnel: { up: false } })), /tunnel is down/)
  assert.match(summary(at({ ready: true, on: true, setup: { phase: 'failed' } })), /^On\./)
})

test('the command adds the key and keeps what is there', () => {
  assert.match(addCommand('ssh-ed25519 AAAA me@pi'), /echo 'ssh-ed25519 AAAA me@pi' >> ~\/\.ssh\/authorized_keys/)
})

test('a port that is no number is not taken for the usual one', () => {
  assert.deepEqual(target({ host: ' h ', port: '', user: ' u ' }), { host: 'h', port: 0, user: 'u' })
  assert.equal(target({ host: 'h', port: '2222', user: '' }).port, 2222)
  assert.equal(target({ host: 'h', port: '22x', user: '' }).port, -1)
})

test('it is said to be all right only when nothing went straight out', () => {
  assert.equal(verdict(null), null)
  assert.equal(verdict({ viaVps: false, direct: 3, vps: 0 }).tone, '')
  const good = verdict({ viaVps: true, direct: 0, vps: 9 }, { up: true })
  assert.equal(good.tone, 'good')
  assert.match(good.body, /By the VPS: 9\. Straight from home: 0\./)
  assert.match(verdict({ viaVps: true, direct: 0, vps: 0, home: 2 }, { up: true }).body, /On your own network: 2\./)
  assert.equal(verdict({ viaVps: true, direct: 0, vps: 9 }, { up: false }).tone, 'warn')
  assert.equal(verdict({ viaVps: true, direct: 1, vps: 9 }, { up: true }).tone, 'bad')
})

/** A page, as far as copying goes. */
function page({ secure, refuse = false, exec = true }) {
  const seen = { clipboard: null, field: null }
  return {
    seen,
    isSecureContext: secure,
    navigator: secure ? { clipboard: { writeText: async (t) => { if (refuse) throw new Error('no'); seen.clipboard = t } } } : {},
    document: {
      activeElement: null,
      body: { append: (el) => { seen.field = el } },
      createElement: () => ({ focus() {}, setSelectionRange() {}, remove() { this.removed = true } }),
      execCommand: () => exec,
    },
  }
}

test('copying works over plain http too, where there is no clipboard', async () => {
  const modern = page({ secure: true })
  assert.equal(await copy('x', modern), true)
  assert.equal(modern.seen.clipboard, 'x')
  for (const old of [page({ secure: false }), page({ secure: true, refuse: true })]) {
    assert.equal(await copy('x', old), true)
    assert.equal(old.seen.field.value, 'x')
    assert.equal(old.seen.field.removed, true)
  }
  assert.equal(await copy('x', page({ secure: false, exec: false })), false)
})
