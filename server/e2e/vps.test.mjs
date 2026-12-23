// Going by a VPS, set up on an iPhone-sized screen by touch: from the
// settings to a channel that plays, with a pretend VPS that is a real SSH
// server. The portal is at a name only the VPS can reach, so what plays at
// the end can only have come by it.

import { after, before, describe, it } from 'node:test'
import assert from 'node:assert/strict'
import { mkdirSync } from 'node:fs'
import { join } from 'node:path'
import { startServer, startVps, launch, openPage, moving } from './rig.mjs'

const shots = process.env.COBALT_E2E_SHOTS
async function shot(page, name) {
  if (!shots) return
  mkdirSync(shots, { recursive: true })
  await page.screenshot({ path: join(shots, `${name}.png`) })
}
const on = (page, selector) => page.locator(`.screen:not([hidden]) ${selector}`)
const button = (page, name) => on(page, 'button').filter({ hasText: name }).first()

/** Everything to hit is big enough for a finger, and nothing runs off the side. */
async function fitsAFinger(page) {
  const wrong = await page.evaluate(() => {
    const out = []
    for (const el of document.querySelectorAll('.screen:not([hidden]) .vps button, .screen:not([hidden]) .vps summary, .screen:not([hidden]) .vps input')) {
      const box = el.getBoundingClientRect()
      if (!box.width) continue
      if (box.height < 43.5) out.push(`${el.textContent || el.name} is ${box.height} high`)
      if (box.right > innerWidth + 1) out.push(`${el.textContent || el.name} runs off the side`)
      if (el.tagName === 'INPUT' && parseFloat(getComputedStyle(el).fontSize) < 16) out.push(`${el.name} would make Safari zoom`)
    }
    if (document.documentElement.scrollWidth > innerWidth) out.push('the page scrolls sideways')
    return out
  })
  assert.deepEqual(wrong, [])
}

describe('a VPS, set up on a phone', () => {
  let server
  let vps
  let browser
  let page
  let problems
  let expectProblem

  before(async () => {
    server = await startServer()
    vps = await startVps({ 'portal.demo.example:80': new URL(server.demoUrl).host })
    browser = await launch()
    ;({ page, problems, expect: expectProblem } = await openPage(browser, {
      viewport: { width: 390, height: 844 }, hasTouch: true, isMobile: true, ...(shots ? { deviceScaleFactor: 2 } : {}),
    }))
    await page.request.post(`${server.url}/api/profiles`, {
      data: { name: 'Far portal', portalUrl: 'http://portal.demo.example/stalker_portal/c/', mac: '00:1A:79:00:00:01' },
    })
  })
  after(async () => {
    await browser?.close()
    await vps?.stop()
    await server?.stop()
  })

  it('asks which machine, and says what is wrong with one that is none', async () => {
    // The portal cannot be reached from here: that is the point.
    expectProblem(/502 \(Bad Gateway\)/)
    expectProblem(/422/)
    await page.goto(server.url)
    await button(page, 'VPS proxy').tap()
    await on(page, 'input[name=vps-host]').waitFor()
    await fitsAFinger(page)
    await button(page, 'Next').tap()
    await on(page, '.field-error').waitFor()
    await on(page, 'input[name=vps-host]').fill('127.0.0.1')
    await on(page, 'input[name=vps-port]').fill(String(vps.port))
    await shot(page, 'phone-vps-aim')
    await button(page, 'Next').tap()
  })

  it('shows a key to copy, as it is and as a command', async () => {
    const key = await on(page, '.copyable code').first().innerText()
    assert.match(key, /^ssh-ed25519 AAAA\S+ cobalt-tv/)
    await fitsAFinger(page)
    await button(page, 'Copy the key').tap()
    await page.locator('.toast').filter({ hasText: 'Copied' }).waitFor()
    await on(page, 'summary').filter({ hasText: 'scan it' }).tap()
    await page.waitForFunction(() => document.querySelector('.screen:not([hidden]) .qr')?.naturalWidth > 0)
    await shot(page, 'web-p7-vps-key')
  })

  it('says so when the key is not there yet', async () => {
    await button(page, 'I’ve added it').tap()
    await button(page, 'Yes, it’s mine').tap()
    await on(page, '.notice.bad').filter({ hasText: 'doesn’t know the key' }).waitFor()
    await fitsAFinger(page)
  })

  it('does the rest by itself, with a bar', async () => {
    await button(page, 'Show the key').tap()
    await vps.authorize(await on(page, '.copyable code').first().innerText())
    await button(page, 'I’ve added it').tap()
    // It has agreed to the machine already, and is not asked again.
    await on(page, '.steps .running').filter({ hasText: 'Install' }).waitFor()
    await fitsAFinger(page)
    await shot(page, 'phone-vps-setup')
    await on(page, '.notice.good').filter({ hasText: 'Everything goes by the VPS' }).waitFor({ timeout: 30_000 })
    await fitsAFinger(page)
    await shot(page, 'web-p8-vps-on')
  })

  it('plays a channel only the VPS can reach', async () => {
    await page.goto(server.url)
    await on(page, 'button').filter({ hasText: 'Far portal' }).first().tap()
    await on(page, '.channel-main').first().tap()
    await moving(page)
  })

  it('shows in the diagnostics that nothing went straight there', async () => {
    const seen = await (await page.request.get(`${server.url}/api/diagnostics`)).json()
    assert.equal(seen.route.viaVps, true)
    assert.equal(seen.route.direct, 0)
    assert.ok(seen.route.vps >= 2, `only ${seen.route.vps} went by the VPS`)
    assert.ok(seen.route.recent.every((c) => c.way === 'vps'))
    // The portal that was open opens again; the way there is by its settings.
    await page.goto(server.url)
    await on(page, '.rail .tab').filter({ hasText: 'Settings' }).tap()
    await on(page, '.settings').filter({ hasText: 'Everything for your portals goes by 127.0.0.1' }).waitFor()
    await button(page, 'VPS proxy').tap()
    await button(page, 'See where things go').tap()
    const notice = on(page, '.ways .notice.good')
    await notice.waitFor()
    assert.match(await notice.innerText(), /Straight from home: 0/)
    await shot(page, 'phone-vps-diagnostics')
  })

  it('asks before it goes straight from home again, and stays off', async () => {
    await page.goBack()
    await button(page, 'Switch it off').tap()
    await on(page, '.notice').filter({ hasText: 'It is still on' }).waitFor()
    await fitsAFinger(page)
    await button(page, 'Yes, switch it off').tap()
    await on(page, '.notice').filter({ hasText: 'Switched off' }).waitFor()
    assert.equal((await (await page.request.get(`${server.url}/api/vps`)).json()).on, false)
    await page.goBack()
    await button(page, 'VPS proxy').tap()
    await on(page, '.notice').filter({ hasText: 'Switched off' }).waitFor()
    assert.deepEqual(problems, [])
  })
})
