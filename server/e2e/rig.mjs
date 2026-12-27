// A Cobalt server with its demo portal, and a browser pointed at it.

import { spawn } from 'node:child_process'
import { mkdtempSync, rmSync, statSync } from 'node:fs'
import { createServer } from 'node:net'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { createRequire } from 'node:module'

// By require, so that a Playwright installed for the whole machine is found
// as well as one installed here.
const { chromium } = createRequire(import.meta.url)('playwright')

/** A port nothing is listening on, on this machine. */
function freePort() {
  return new Promise((resolve, reject) => {
    const probe = createServer()
    probe.once('error', reject)
    probe.listen(0, '127.0.0.1', () => {
      const { port } = probe.address()
      probe.close(() => resolve(port))
    })
  })
}

/**
 * Starts `cobalt serve --demo` on free ports, with a data directory of its
 * own: `{ url, demoUrl, shareUrl, stored(path), stop() }`. The binary is COBALT_BIN, which the
 * caller builds first (see the Makefile's e2e target). `env` adds to its
 * environment.
 */
export async function startServer(env = {}) {
  const bin = process.env.COBALT_BIN
  if (!bin) throw new Error('COBALT_BIN is not set: build the server and point it there (make e2e does both)')
  const port = await freePort()
  const demoPort = await freePort()
  const data = mkdtempSync(join(tmpdir(), 'cobalt-e2e-'))
  const child = spawn(bin, ['serve', '--demo', '--bind', '127.0.0.1', '--port', String(port), '--demo-port', String(demoPort), '--data', data], {
    env: { ...process.env, ...env },
    stdio: ['ignore', 'ignore', 'pipe'],
  })
  let log = ''
  child.stderr.on('data', (chunk) => {
    log += chunk
  })
  const url = `http://127.0.0.1:${port}`
  const deadline = Date.now() + 10_000
  for (;;) {
    try {
      const res = await fetch(`${url}/api/info`)
      if (res.ok) break
    } catch {
      // Not up yet.
    }
    if (child.exitCode !== null || Date.now() > deadline) {
      child.kill()
      throw new Error(`the server did not start:\n${log}`)
    }
    await new Promise((r) => setTimeout(r, 100))
  }
  return {
    url,
    demoUrl: `http://127.0.0.1:${demoPort}/stalker_portal/c/`,
    /** The demo's pretend share, and a file on it by its path: `{ status, bytes }`. */
    shareUrl: `http://127.0.0.1:${demoPort}/dav/`,
    async stored(path) {
      const res = await fetch(`http://127.0.0.1:${demoPort}/dav/${path.split('/').map(encodeURIComponent).join('/')}`, {
        headers: { Authorization: `Basic ${Buffer.from('cobalt:open sesame').toString('base64')}` },
      })
      return { status: res.status, bytes: (await res.arrayBuffer()).byteLength }
    },
    /** A folder on the server's own disk to save into, and a file in it by its path: its size, or -1. */
    folder: join(data, 'saved'),
    inFolder(path) {
      try {
        return statSync(join(data, 'saved', path)).size
      } catch {
        return -1
      }
    },
    log: () => log,
    async stop() {
      child.kill('SIGTERM')
      await new Promise((r) => child.once('exit', r))
      rmSync(data, { recursive: true, force: true })
    },
  }
}

/**
 * A browser. COBALT_E2E_CHANNEL names an installed one to use in place of
 * Playwright's own ("chrome"): Playwright's Chromium is not everywhere built
 * with H.264 and AAC, and the demo portal's streams are those.
 */
export function launch() {
  const channel = process.env.COBALT_E2E_CHANNEL
  return chromium.launch(channel ? { channel } : {})
}

/**
 * A page that fails the test it is used in if the app logs an error, throws,
 * or breaks its own content security policy. `problems` gathers them;
 * `expect` lists patterns of ones a test brings about on purpose.
 */
export async function openPage(browser, options = {}) {
  const context = await browser.newContext({ viewport: { width: 1280, height: 720 }, ...options })
  const page = await context.newPage()
  // Long enough for a stream to start; short enough that a step that will
  // never pass does not hold the rest up.
  page.setDefaultTimeout(12_000)
  const problems = []
  const expected = []
  const note = (text) => {
    if (!expected.some((pattern) => pattern.test(text))) problems.push(text)
  }
  page.on('pageerror', (error) => note(`uncaught: ${error.message}`))
  page.on('console', (message) => {
    if (message.type() === 'error') note(`console: ${message.text()}`)
  })
  return { context, page, problems, expect: (pattern) => expected.push(pattern) }
}

/** A remote: keys, one after another, with the pause a thumb leaves. */
export async function press(page, ...keys) {
  for (const key of keys) {
    await page.keyboard.press(key)
    await page.waitForTimeout(80)
  }
}

/** The text of what has the focus, on one line. */
export function focused(page) {
  return page.evaluate(() => (document.activeElement && document.activeElement !== document.body
    ? document.activeElement.textContent.replace(/\s+/g, ' ').trim()
    : ''))
}

/** The video as it stands: `{ time, width, paused, duration }`, or null with no player open. */
export function video(page) {
  return page.evaluate(() => {
    const v = document.querySelector('.deck:not(.idle) video')
    return v ? { time: v.currentTime, width: v.videoWidth, paused: v.paused, duration: v.duration } : null
  })
}

/**
 * Waits until the picture is moving: a frame decoded, and the clock running.
 * Resolves with the video's state.
 */
export async function moving(page, timeout = 20_000) {
  await page.waitForFunction(() => {
    const v = document.querySelector('.deck:not(.idle) video')
    if (!v || v.videoWidth === 0 || v.paused) return false
    if (v.dataset.seenAt === undefined || Number(v.dataset.seenAt) > v.currentTime) {
      v.dataset.seenAt = String(v.currentTime)
      return false
    }
    return v.currentTime > Number(v.dataset.seenAt) + 0.3
  }, undefined, { timeout, polling: 200 })
  await page.evaluate(() => {
    delete document.querySelector('.deck:not(.idle) video').dataset.seenAt
  })
  return video(page)
}

/** The title on the player's banner. */
export function nowPlaying(page) {
  return page.evaluate(() => {
    const h = document.querySelector('.deck.full .banner h1')
    return h ? h.textContent.replace(/\s+/g, ' ').replace('★', '').trim() : null
  })
}

/**
 * Starts a pretend VPS (cmd/fakevps, at FAKEVPS_BIN), which installs the
 * server's own binary: `{ port, authorize(line), stop() }`. `hosts` says where
 * each host:port it is asked for really is.
 */
export async function startVps(hosts) {
  const bin = process.env.FAKEVPS_BIN
  if (!bin) throw new Error('FAKEVPS_BIN is not set: make e2e builds it and points there')
  const data = mkdtempSync(join(tmpdir(), 'cobalt-vps-'))
  const child = spawn(bin, [process.env.COBALT_BIN, data, ...Object.entries(hosts).map(([name, at]) => `${name}=${at}`)], {
    stdio: ['pipe', 'pipe', 'inherit'],
  })
  const lines = []
  const waiting = []
  let rest = ''
  child.stdout.on('data', (chunk) => {
    const parts = (rest + chunk).split('\n')
    rest = parts.pop()
    for (const line of parts) (waiting.shift() || ((l) => lines.push(l)))(line)
  })
  const line = () => (lines.length ? Promise.resolve(lines.shift()) : new Promise((r) => waiting.push(r)))
  const { port } = JSON.parse(await line())
  return {
    port,
    async authorize(key) {
      child.stdin.write(`${key}\n`)
      const said = await line()
      if (said !== 'added') throw new Error(`the VPS would not take the key: ${said}`)
    },
    async stop() {
      child.stdin.end()
      await new Promise((r) => child.once('exit', r))
      rmSync(data, { recursive: true, force: true })
    },
  }
}
