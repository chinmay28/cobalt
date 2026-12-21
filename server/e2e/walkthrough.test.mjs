// The whole app, as someone with a remote meets it: a television-sized
// window, and nothing but keys. Each step picks up where the last left off.
//
// The portal is the server's own demo, whose streams are real ones (HLS, a
// raw transport stream, an MP4), so "plays" here means frames were decoded
// and the clock moved.

import { after, before, describe, it } from 'node:test'
import assert from 'node:assert/strict'
import { mkdirSync } from 'node:fs'
import { join } from 'node:path'
import { startServer, launch, openPage, press, focused, video, moving, nowPlaying } from './rig.mjs'

const DEMO_MAC = '00:1A:79:00:00:01'
const BLOCKED_MAC = '00:1A:79:00:00:99'

/** COBALT_E2E_SHOTS names a directory to leave pictures of the screens in. */
const shots = process.env.COBALT_E2E_SHOTS
async function shot(page, name) {
  if (!shots) return
  mkdirSync(shots, { recursive: true })
  await page.screenshot({ path: join(shots, `${name}.png`) })
}

const visible = (page, selector) => page.locator(`.screen:not([hidden]) ${selector}`)
const text = (page, selector) => visible(page, selector).first().innerText()

describe('with a remote, on a television', () => {
  let server
  let browser
  let page
  let problems
  let expectProblem

  before(async () => {
    server = await startServer()
    browser = await launch()
    ;({ page, problems, expect: expectProblem } = await openPage(browser, shots ? { deviceScaleFactor: 2 } : {}))
    await page.goto(server.url)
  })
  after(async () => {
    await browser?.close()
    await server?.stop()
  })

  it('starts with no portals, and says how to add one', async () => {
    await visible(page, '.hint').waitFor()
    assert.match(await text(page, '.hint'), /easier to type on a phone/)
    assert.equal(await focused(page), 'Add a portal')
    await shot(page, 'first-run')
  })

  it('opens the demo portal on its channels', async () => {
    await press(page, 'ArrowRight')
    assert.equal(await focused(page), 'Try the demo portal')
    await press(page, 'Enter')
    await visible(page, '.channels .channel').first().waitFor()
    assert.equal(await visible(page, '.channels .channel').count(), 10)
    // The focus is on the first channel, not left behind on the bar of sections.
    await page.waitForFunction(() => document.activeElement?.dataset.channel === '101')
    // What is on now is there without asking channel by channel.
    await visible(page, '.channel .now-line .times').first().waitFor()
    await shot(page, 'live-tv')
  })

  it('plays an HLS channel', async () => {
    await press(page, 'Enter')
    const playing = await moving(page)
    assert.equal(playing.width, 426)
    assert.equal(await nowPlaying(page), 'Harbour News 24')
    assert.equal(await text(page, '.banner-number'), '101')
    await visible(page, '.banner-now strong').waitFor()
  })

  it('changes channel with Up, to a raw transport stream', async () => {
    await press(page, 'ArrowUp', 'ArrowUp', 'ArrowUp')
    await page.waitForFunction(() => document.querySelector('.banner h1')?.textContent.includes('Sport One'))
    const playing = await moving(page)
    assert.equal(playing.width, 426)
    assert.equal(playing.duration, Infinity)
    // It is the demo's one favourite, and says so.
    await visible(page, '.banner h1 .star.on').waitFor()
    await shot(page, 'player')
  })

  it('goes to a channel by its number', async () => {
    await press(page, '3', '0', '2')
    await visible(page, '.number-entry').waitFor()
    assert.match(await text(page, '.number-entry'), /^302/)
    await page.waitForFunction(() => document.querySelector('.banner h1')?.textContent.includes('Premiere Films'))
    await moving(page)
  })

  it('goes back to the last channel', async () => {
    await press(page, 'l')
    await page.waitForFunction(() => document.querySelector('.banner h1')?.textContent.includes('Sport One'))
    await moving(page)
  })

  it('keeps a channel as a favourite from the player', async () => {
    await press(page, 'ArrowUp')
    await page.waitForFunction(() => document.querySelector('.banner h1')?.textContent.includes('Sport Two HD'))
    await press(page, 'm')
    await visible(page, '.banner h1 .star.on').waitFor()
    await moving(page)
  })

  it('closes the player with Back, and remembers what was watched', async () => {
    await press(page, 'Escape')
    await visible(page, '.channels').waitFor()
    assert.equal(await video(page), null)
    // Back where it was opened from.
    assert.match(await focused(page), /Harbour News 24/)
    // Left to the groups: the arrows stay in the section; Recent has the four watched.
    await press(page, 'ArrowLeft')
    assert.equal(await focused(page), 'All channels')
    await press(page, 'ArrowDown', 'ArrowDown', 'Enter')
    assert.equal(await text(page, '.bar-top h1'), 'Recent')
    assert.deepEqual(
      await visible(page, '.channels .channel-text strong').allInnerTexts(),
      ['Sport Two HD', 'Sport One', 'Premiere Films', 'Harbour News 24'],
    )
    await press(page, 'ArrowUp', 'Enter')
    assert.equal(await text(page, '.bar-top h1'), 'Favourites')
    assert.deepEqual(await visible(page, '.channels .channel-text strong').allInnerTexts(), ['Sport One', 'Sport Two HD'])
  })

  it('shows a day of the guide, and plays a programme the portal kept', async () => {
    await press(page, 'Escape')
    assert.match(await focused(page), /Live TV/)
    await press(page, 'ArrowDown', 'Enter')
    await visible(page, '.programme.now').waitFor()
    // It opens on the channel watched last. Into the guide: at what is on now.
    assert.equal(await text(page, '.tab-guide .bar-top h1'), 'Sport Two HD')
    await press(page, 'ArrowRight')
    assert.match(await focused(page), /On now/)
    // Left, to the channels, at the one showing; up to a news channel, which the portal keeps.
    await press(page, 'ArrowLeft')
    assert.match(await focused(page), /Sport Two HD/)
    await press(page, 'ArrowUp', 'ArrowUp', 'ArrowUp', 'ArrowUp', 'Enter')
    await page.waitForFunction(() => document.querySelector('.tab-guide .bar-top h1')?.textContent === 'Harbour News 24')
    await visible(page, '.programme.now').waitFor()
    await shot(page, 'guide')
    // Right, to the days, at today; yesterday is all in the past, and kept.
    await press(page, 'ArrowRight')
    assert.equal(await focused(page), 'Today')
    await press(page, 'ArrowLeft', 'Enter')
    await page.waitForFunction(() => !document.querySelector('.tab-guide .programme.now') && document.querySelector('.tab-guide .programme'))
    await press(page, 'ArrowDown')
    assert.match(await focused(page), /Watch again/)
    await press(page, 'Enter')
    const playing = await moving(page)
    assert.ok(playing.duration > 60 && playing.duration < 600, `a programme has a length, got ${playing.duration}`)
    await visible(page, '.seek').waitFor()
    await press(page, 'Escape')
    await visible(page, '.programmes').waitFor()
    assert.match(await focused(page), /Watch again/)
  })

  it('plays a film, moves through it, and keeps the place', async () => {
    await press(page, 'Escape', 'ArrowDown', 'Enter')
    await visible(page, '.cards .card-item').first().waitFor()
    assert.equal(await visible(page, '.cards .card-item').count(), 5)
    await press(page, 'ArrowRight')
    assert.match(await focused(page), /The Long Harbour/)
    // Posters come through the server, and load.
    await visible(page, '.picture.poster.loaded').first().waitFor()
    await shot(page, 'library')
    await press(page, 'ArrowRight', 'Enter')
    let playing = await moving(page)
    assert.equal(await nowPlaying(page), 'Salt and Iron')
    assert.equal(Math.round(playing.duration), 120)
    await press(page, 'ArrowRight')
    await page.waitForFunction(() => document.querySelector('video').currentTime >= 30)
    playing = await moving(page)
    // OK pauses, OK plays.
    await press(page, 'Enter')
    assert.equal((await video(page)).paused, true)
    await press(page, 'Enter')
    assert.equal((await video(page)).paused, false)
    await shot(page, 'film')
    await press(page, 'Escape')
    await visible(page, '.continue').waitFor()
    assert.match(await text(page, '.continue'), /Salt and Iron/)
    assert.match(await text(page, '.continue'), /min left/)
    assert.match(await focused(page), /Salt and Iron/)
  })

  it('picks the film up where it was left', async () => {
    await press(page, 'Enter')
    const playing = await moving(page)
    assert.ok(playing.time >= 30, `should start where it was left, not at ${playing.time}`)
    assert.match(await text(page, '.banner'), /Picked up where it was left/)
    // 0 starts it again; near the end it is finished, and is no longer kept.
    await press(page, '0')
    await page.waitForFunction(() => document.querySelector('video').currentTime < 5)
    await press(page, '9')
    await page.waitForFunction(() => document.querySelector('video').currentTime >= 108)
    await moving(page)
    await press(page, 'Escape')
    await visible(page, '.cards').waitFor()
    assert.equal(await visible(page, '.continue').count(), 0)
  })

  it('opens a series into seasons and episodes, and one episode follows another', async () => {
    assert.match(await focused(page), /Salt and Iron/)
    await press(page, 'ArrowRight', 'ArrowRight', 'ArrowRight')
    assert.match(await focused(page), /Harbour Lights/)
    await press(page, 'Enter')
    await visible(page, '.rows .row-item').first().waitFor()
    assert.deepEqual(await visible(page, '.rows .row-item strong').allInnerTexts(), ['Season 1', 'Season 2'])
    // The list arrived after the screen did; the focus is on it all the same.
    assert.match(await focused(page), /Season 1/)
    await press(page, 'ArrowDown', 'Enter')
    await page.waitForFunction(() => document.querySelector('.screen:not([hidden]) .header h1')?.textContent === 'Season 2')
    await visible(page, '.rows .row-item').nth(3).waitFor()
    assert.equal(await text(page, '.header-title p'), 'Video club · Harbour Lights')
    await shot(page, 'episodes')
    await press(page, 'ArrowDown', 'ArrowDown', 'Enter')
    await moving(page)
    assert.equal(await nowPlaying(page), 'Episode 3')
    assert.equal(await text(page, '.banner-text p'), 'Video club · Harbour Lights · Season 2')
    // To its end: the next begins by itself.
    await page.evaluate(() => {
      const v = document.querySelector('.screen:not([hidden]) video')
      v.currentTime = v.duration - 1
    })
    await page.waitForFunction(() => document.querySelector('.screen:not([hidden]) .banner h1')?.textContent.includes('Episode 4'), undefined, { timeout: 15_000 })
    await moving(page)
    // And after the last, back to the list.
    await page.evaluate(() => {
      const v = document.querySelector('.screen:not([hidden]) video')
      v.currentTime = v.duration - 1
    })
    await visible(page, '.rows .row-item').first().waitFor({ timeout: 15_000 })
    assert.equal(await video(page), null)
    assert.match(await focused(page), /Episode 3/)
    await press(page, 'Escape', 'Escape')
    await visible(page, '.cards').waitFor()
  })

  it('plays a radio station, and shows an empty shelf as one', async () => {
    assert.match(await focused(page), /Harbour Lights/)
    await press(page, 'ArrowUp', 'ArrowRight', 'ArrowRight', 'Enter')
    await page.waitForFunction(() => document.querySelector('.tab-library .chips [aria-current="true"]')?.textContent === 'Radio')
    await visible(page, '.rows .row-item').first().waitFor()
    await press(page, 'ArrowDown', 'ArrowDown', 'Enter')
    await moving(page)
    assert.equal(await nowPlaying(page), 'Harbour Radio')
    // Up is the next station, as it is the next channel.
    await press(page, 'ArrowUp')
    await page.waitForFunction(() => document.querySelector('.screen:not([hidden]) .banner h1')?.textContent.includes('Night Tide Jazz'))
    await moving(page)
    await press(page, 'Escape')
    await press(page, 'ArrowUp', 'ArrowUp', 'ArrowRight', 'Enter')
    await page.waitForFunction(() => document.querySelector('.tab-library .chips [aria-current="true"]')?.textContent === 'Karaoke')
    await visible(page, '.tab-library .empty').waitFor()
    assert.match(await text(page, '.tab-library .empty'), /nothing here/)
  })

  it('finds channels, films and series by name', async () => {
    await press(page, 'Escape', 'ArrowDown', 'Enter', 'ArrowRight')
    await page.waitForFunction(() => document.activeElement?.name === 'q')
    await page.keyboard.type('harbour')
    await press(page, 'Enter')
    await visible(page, '.tab-search .cards').first().waitFor()
    assert.deepEqual(await visible(page, '.tab-search h2').allInnerTexts(), ['Channels', 'Video club', 'Series'])
    assert.deepEqual(await visible(page, '.tab-search .rows strong').allInnerTexts(), ['Harbour News 24'])
    assert.deepEqual(await visible(page, '.tab-search .cards strong').allInnerTexts(), ['The Long Harbour', 'Harbour Lights'])
    await shot(page, 'search')
    // Down out of the field, to the channel found; it plays.
    await press(page, 'ArrowDown', 'Enter')
    await moving(page)
    assert.equal(await nowPlaying(page), 'Harbour News 24')
    await press(page, 'Escape')
  })

  it('says what the portal says of the account', async () => {
    await press(page, 'Escape', 'ArrowDown', 'Enter')
    await visible(page, '.settings').waitFor()
    const settings = await text(page, '.settings')
    assert.match(settings, /Demo portal/)
    assert.match(settings, new RegExp(DEMO_MAC))
    assert.match(settings, /2027-06-30/)
    assert.match(settings, /not encrypted/)
    await shot(page, 'settings')
  })

  it('will not save a portal with a MAC that is not one', async () => {
    await press(page, 'ArrowRight')
    assert.equal(await focused(page), 'Edit this portal')
    await press(page, 'Enter')
    await visible(page, 'input[name="mac"]').waitFor()
    await visible(page, 'input[name="mac"]').fill('not a mac')
    expectProblem(/422/)
    await visible(page, 'button[type="submit"]').click()
    await visible(page, '.field-error').waitFor()
    assert.equal(await text(page, '.field-error'), 'Twelve hex digits, like 00:1A:79:12:34:56')
    await shot(page, 'editor')
  })

  it('says so plainly when the portal turns the box away', async () => {
    await visible(page, 'input[name="mac"]').fill(BLOCKED_MAC)
    expectProblem(/502/)
    await visible(page, 'button[type="submit"]').click()
    await visible(page, '.notice.bad').waitFor()
    assert.equal(await text(page, '.notice.bad h2'), 'This MAC address isn’t registered')
    await shot(page, 'refused')
    // From there: edit it back, and it opens again.
    await page.getByRole('button', { name: 'Edit this portal' }).click()
    await visible(page, 'input[name="mac"]').fill(DEMO_MAC)
    await visible(page, 'button[type="submit"]').click()
    // Back where it was: in the settings, with the portal open again.
    await visible(page, '.settings').waitFor()
    assert.match(await text(page, '.settings'), new RegExp(DEMO_MAC))
    assert.match(await text(page, '.settings'), /2027-06-30/)
  })

  it('never logged an error or broke its own security policy', () => {
    assert.deepEqual(problems, [])
  })
})

describe('on a phone', () => {
  let server
  let browser
  let page
  let problems

  before(async () => {
    server = await startServer()
    browser = await launch()
    ;({ page, problems } = await openPage(browser, { viewport: { width: 390, height: 844 }, hasTouch: true, isMobile: true, deviceScaleFactor: shots ? 2 : 1 }))
    await page.goto(server.url)
  })
  after(async () => {
    await browser?.close()
    await server?.stop()
  })

  it('adds a portal by typing it in', async () => {
    await page.getByRole('button', { name: 'Add a portal' }).tap()
    await visible(page, 'input[name="name"]').fill('Demo by hand')
    await visible(page, 'input[name="portalUrl"]').fill(server.demoUrl)
    await visible(page, 'input[name="mac"]').fill('001a79000002')
    await visible(page, 'button[type="submit"]').tap()
    await page.getByRole('button', { name: /Demo by hand/ }).first().tap()
    await visible(page, '.channels .channel').first().waitFor()
  })

  it('has its sections along the bottom, and no horizontal scroll', async () => {
    const rail = await visible(page, '.rail').boundingBox()
    assert.ok(rail.y > 700, `the bar of sections should be at the bottom, not at y=${rail.y}`)
    assert.equal(await page.evaluate(() => document.documentElement.scrollWidth), 390)
    await shot(page, 'phone-live')
  })

  it('plays a channel at a tap, with buttons to touch', async () => {
    await visible(page, '.channel-main').nth(3).tap()
    await moving(page)
    assert.equal(await nowPlaying(page), 'Sport One')
    await page.getByRole('button', { name: 'Next channel' }).tap()
    await page.waitForFunction(() => document.querySelector('.banner h1')?.textContent.includes('Sport Two HD'))
    await moving(page)
    await shot(page, 'phone-player')
    await page.getByRole('button', { name: 'Close' }).tap()
    await visible(page, '.channels').waitFor()
  })

  it('stars a channel at a tap', async () => {
    await page.getByRole('button', { name: 'Add World Report to favourites' }).tap()
    await page.getByRole('button', { name: 'Remove World Report from favourites' }).waitFor()
  })

  it('never logged an error', () => {
    assert.deepEqual(problems, [])
  })
})

describe('behind a password', () => {
  let server
  let browser
  let page

  before(async () => {
    server = await startServer({ COBALT_PASSWORD: 'open sesame' })
    browser = await launch()
    ;({ page } = await openPage(browser))
    await page.goto(server.url)
  })
  after(async () => {
    await browser?.close()
    await server?.stop()
  })

  it('asks for it, and turns a wrong one away', async () => {
    await visible(page, 'input[name="password"]').waitFor()
    await page.waitForFunction(() => document.activeElement?.name === 'password')
    await page.keyboard.type('open says me')
    await press(page, 'Enter')
    await visible(page, '.field-error').waitFor()
    assert.match(await text(page, '.field-error'), /isn’t the password/)
  })

  it('lets the right one in, and out again', async () => {
    await visible(page, 'input[name="password"]').fill('open sesame')
    await press(page, 'Enter')
    await page.getByRole('button', { name: 'Try the demo portal' }).click()
    await visible(page, '.channels .channel').first().waitFor()
    await page.getByRole('button', { name: 'Settings' }).click()
    await page.getByRole('button', { name: 'Sign out' }).click()
    await visible(page, 'input[name="password"]').waitFor()
    // And nothing is given to a caller who has not signed in.
    const res = await page.request.get(`${server.url}/api/profiles`)
    assert.equal(res.status(), 401)
  })
})
