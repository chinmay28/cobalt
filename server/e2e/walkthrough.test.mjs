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

const visible = (page, selector) => page.locator(selector.split(',').map((one) => `.screen:not([hidden]) ${one.trim()}:visible`).join(', '))
const text = (page, selector) => visible(page, selector).first().innerText()
/** Waits for the full-screen player to say it is playing `name`. */
const title = (page, name) => page.waitForFunction((n) => document.querySelector('.deck.full .banner h1')?.textContent.includes(n), name)
/** Puts the focus on something, as the arrows would, and presses OK. */
async function ok(page, locator) {
  await locator.first().focus()
  await press(page, 'Enter')
}
/** Brings up what a tap on the picture brings up, if it is not showing. */
async function reveal(page) {
  if (await page.locator('.deck.full.with-banner').count()) return
  await page.locator('.deck.full').tap({ position: { x: 195, y: 180 } })
  await page.locator('.deck.full.with-banner').waitFor()
}
/** Presses a finger on something and keeps it there long enough to count as holding. */
/** A phone's tile for the category called `name`, pinned or not. */
const tile = (page, name, within = '') =>
  visible(page, `${within} .tiles .tile`).filter({ has: page.locator('strong', { hasText: new RegExp(`^(📌 )?${name}$`) }) })

async function longPress(page, locator) {
  await locator.scrollIntoViewIfNeeded()
  const box = await locator.boundingBox()
  const point = { x: Math.round(box.x + box.width / 2), y: Math.round(box.y + box.height / 2) }
  const cdp = await page.context().newCDPSession(page)
  await cdp.send('Input.dispatchTouchEvent', { type: 'touchStart', touchPoints: [point] })
  await page.waitForTimeout(750)
  await cdp.send('Input.dispatchTouchEvent', { type: 'touchEnd', touchPoints: [] })
  await cdp.detach()
}
/** The size of the demo portal's one film, which every film and episode of it is. */
const FILM_BYTES = 392427
/** Holds a key down long enough to count as holding. */
async function hold(page, key) {
  await page.keyboard.down(key)
  await page.waitForTimeout(750)
  await page.keyboard.up(key)
  await page.waitForTimeout(100)
}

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

  it('plays an HLS channel, the whole screen', async () => {
    await press(page, 'Enter')
    const playing = await moving(page)
    assert.equal(playing.width, 426)
    assert.equal(await nowPlaying(page), 'Harbour News 24')
    assert.equal(await page.locator('.deck.full .banner-number').innerText(), '101')
    await page.locator('.deck.full .banner-now strong').waitFor()
  })

  it('changes channel with Up, to a raw transport stream', async () => {
    await press(page, 'ArrowUp', 'ArrowUp', 'ArrowUp')
    await title(page, 'Sport One')
    const playing = await moving(page)
    assert.equal(playing.width, 426)
    assert.equal(playing.duration, Infinity)
    // It is the demo's one favourite, and says so.
    await page.locator('.deck.full .banner h1 .star.on').waitFor()
    await shot(page, 'player')
  })

  it('goes to a channel by its number, and back to the last one', async () => {
    await press(page, '3', '0', '2')
    await page.locator('.deck .number-entry').waitFor()
    await title(page, 'Premiere Films')
    await moving(page)
    await press(page, 'l')
    await title(page, 'Sport One')
    await moving(page)
  })

  it('goes on playing beside the list when Back leaves the picture', async () => {
    await press(page, 'Escape')
    await visible(page, '.preview').waitFor()
    await page.locator('.deck.mini').waitFor()
    await moving(page)
    assert.match(await text(page, '.preview-title'), /Sport One/)
    assert.match(await text(page, '.channel.on'), /Sport One/)
    // Small, it is where the list left room for it.
    const [slot, deck] = await Promise.all([visible(page, '.preview .slot').boundingBox(), page.locator('.deck.mini').boundingBox()])
    assert.ok(Math.abs(slot.x - deck.x) < 3 && Math.abs(slot.width - deck.width) < 3, 'the picture sits in the place left for it')
    await shot(page, 'live-preview')
    // OK on the channel that is playing makes it the whole screen again, without starting it again.
    await ok(page, visible(page, '.channel.on .channel-main'))
    await page.locator('.deck.full').waitFor()
    assert.equal(await nowPlaying(page), 'Sport One')
    await press(page, 'Escape')
    await page.locator('.deck.mini').waitFor()
  })

  it('stops when told to, and remembers what was watched', async () => {
    await ok(page, visible(page, '.preview .button'))
    await page.locator('.deck.idle').waitFor()
    assert.equal(await video(page), null)
    await ok(page, visible(page, '.groups .button').filter({ hasText: 'Recent' }))
    assert.equal(await text(page, '.bar-top h1'), 'Recent')
    assert.deepEqual(
      await visible(page, '.channels .channel-text strong').allInnerTexts(),
      ['Sport One', 'Premiere Films', 'Harbour News 24'],
    )
  })

  it('keeps a favourite when OK is held on a channel', async () => {
    await visible(page, '.channels [data-channel="302"]').focus()
    await hold(page, 'Enter')
    await page.getByRole('button', { name: 'Remove Premiere Films from favourites' }).waitFor()
    assert.equal(await video(page), null, 'holding is not choosing')
    await ok(page, visible(page, '.groups .button').filter({ hasText: 'Favourites' }))
    assert.deepEqual(await visible(page, '.channels .channel-text strong').allInnerTexts(), ['Sport One', 'Premiere Films'])
  })

  it('pins a category to the top and hides another', async () => {
    await press(page, 'm')
    await visible(page, '.cats').waitFor()
    const names = await visible(page, '.cat-row .cat-name .grow').allInnerTexts()
    assert.deepEqual(names.slice(0, 3), ['All', '★ Favourites', 'Recent'])
    const [first, second] = names.slice(3)
    await ok(page, visible(page, '.cat-row').filter({ hasText: second }).getByRole('button', { name: 'Pin', exact: true }))
    await ok(page, visible(page, '.cat-row').filter({ hasText: first }).getByRole('button', { name: 'Hide', exact: true }))
    assert.match(await text(page, '.cats'), /Pinned[\s\S]*Hidden/)
    await shot(page, 'categories')
    await press(page, 'Escape')
    await visible(page, '.groups-title').first().waitFor()
    const shelf = await visible(page, '.groups .button.group .grow').allInnerTexts()
    assert.equal(shelf[3], `📌 ${second}`, 'the pinned one comes straight after the lists that are always there')
    assert.ok(!shelf.includes(first), 'the hidden one is gone from the shelf')
    assert.match(await text(page, '.hidden-count'), /1 hidden/)
    // What a hidden category holds is not in All either.
    await ok(page, visible(page, '.groups .button').filter({ hasText: /^All/ }))
    const left = await visible(page, '.channels .channel').count()
    assert.ok(left > 0 && left < 10, `All should have lost the hidden category's channels, has ${left}`)
    // And it is kept by the server, for every screen that opens this portal.
    const kept = await page.evaluate(async () => {
      const profiles = await (await fetch('/api/profiles')).json()
      const opened = await (await fetch(`/api/profiles/${profiles[0].id}/open`, { method: 'POST' })).json()
      return Object.keys(opened.kept || {})
    })
    assert.ok(kept.some((k) => k.startsWith('cats-itv')), `the server keeps the categories, it has ${kept}`)
  })

  it('shows the guide as a grid, and one channel\'s day', async () => {
    await ok(page, visible(page, '.rail .tab').filter({ hasText: 'Guide' }))
    await visible(page, '.guide-grid .grid-row').first().waitFor()
    await visible(page, '.guide-grid .cell.now').first().waitFor()
    await shot(page, 'guide-grid')
    // OK on what is on now watches it.
    await ok(page, visible(page, '.guide-grid .cell.now'))
    await page.locator('.deck.full').waitFor()
    await moving(page)
    await press(page, 'Escape')
    await ok(page, visible(page, '.rail-preview .button'))
    await page.locator('.deck.idle').waitFor()
    // G is the other way to look at it: one channel, a day at a time.
    await visible(page, '.guide-grid .grid-channel').first().focus()
    await press(page, 'g')
    await visible(page, '.programme.now').waitFor()
    await ok(page, visible(page, '.tab-guide .groups .button').filter({ hasText: 'Harbour News 24' }))
    await page.waitForFunction(() => document.querySelector('.tab-guide .bar-top h1')?.textContent === 'Harbour News 24')
    await visible(page, '.programme.now').waitFor()
    await shot(page, 'guide')
  })

  it('plays a programme the portal kept, from yesterday', async () => {
    await ok(page, visible(page, '.tab-guide .chips .button').filter({ hasText: 'Yesterday' }))
    await page.waitForFunction(() => !document.querySelector('.tab-guide .programme.now') && document.querySelector('.tab-guide .programme'))
    await ok(page, visible(page, '.tab-guide .programme').filter({ hasText: 'Watch again' }))
    const playing = await moving(page)
    assert.ok(playing.duration > 60 && playing.duration < 600, `a programme has a length, got ${playing.duration}`)
    await page.locator('.deck.full .seek').waitFor()
    // A programme is not left playing in a corner: Back ends it.
    await press(page, 'Escape')
    await page.locator('.deck.idle').waitFor()
    await visible(page, '.programmes').waitFor()
    assert.match(await focused(page), /Watch again/)
  })

  it('plays a film, moves through it, and keeps the place', async () => {
    await ok(page, visible(page, '.rail .tab').filter({ hasText: 'Library' }))
    await visible(page, '.cards .card-item').first().waitFor()
    assert.equal(await visible(page, '.cards .card-item').count(), 5)
    // Posters come through the server, and load.
    await visible(page, '.picture.poster.loaded').first().waitFor()
    await shot(page, 'library')
    await ok(page, visible(page, '.cards .card-item').filter({ hasText: 'Salt and Iron' }))
    let playing = await moving(page)
    assert.equal(await nowPlaying(page), 'Salt and Iron')
    assert.equal(Math.round(playing.duration), 120)
    await press(page, 'ArrowRight')
    await page.waitForFunction(() => document.querySelector('.deck video').currentTime >= 30)
    playing = await moving(page)
    // OK pauses, OK plays.
    await press(page, 'Enter')
    assert.equal((await video(page)).paused, true)
    await press(page, 'Enter')
    assert.equal((await video(page)).paused, false)
    await shot(page, 'film')
    await press(page, 'Escape')
    await page.locator('.deck.idle').waitFor()
    assert.match(await focused(page), /Salt and Iron/)
    // It is marked where it was left, and heads a list of its own.
    assert.match(await text(page, '.cards'), /min left/)
    await ok(page, visible(page, '.tab-library .groups .button').filter({ hasText: 'Continue watching' }))
    assert.deepEqual(await visible(page, '.tab-library .item-text strong').allInnerTexts(), ['Salt and Iron'])
  })

  it('picks the film up where it was left', async () => {
    await ok(page, visible(page, '.tab-library .card-item, .tab-library .row-item').filter({ hasText: 'Salt and Iron' }))
    const playing = await moving(page)
    assert.ok(playing.time >= 30, `should start where it was left, not at ${playing.time}`)
    assert.match(await page.locator('.deck .banner').innerText(), /Picked up where it was left/)
    // 0 starts it again; near the end it is finished, and is no longer kept.
    await press(page, '0')
    await page.waitForFunction(() => document.querySelector('.deck video').currentTime < 5)
    await press(page, '9')
    await page.waitForFunction(() => document.querySelector('.deck video').currentTime >= 108)
    await moving(page)
    await press(page, 'Escape')
    await page.locator('.deck.idle').waitFor()
    await visible(page, '.cards .card-item').nth(4).waitFor()
    assert.equal(await visible(page, '.tab-library .groups .button').filter({ hasText: 'Continue watching' }).count(), 0)
  })

  it('shows the library as a list instead of posters, and remembers', async () => {
    await ok(page, page.getByRole('button', { name: 'Show as a list' }))
    await visible(page, '.tab-library .rows .row-item').first().waitFor()
    assert.equal(await page.evaluate(() => localStorage.getItem('cobalt.view-library')), '"list"')
    await ok(page, page.getByRole('button', { name: 'Show as posters' }))
    await visible(page, '.cards .card-item').first().waitFor()
  })

  it('finds a film within its section', async () => {
    await visible(page, '.tab-library input.find').fill('lantern')
    await page.waitForFunction(() => document.querySelectorAll('.tab-library .card-item').length === 1)
    assert.match(await text(page, '.tab-library .card-item'), /A Lantern at Sea/)
    await visible(page, '.tab-library input.find').fill('')
    await visible(page, '.cards .card-item').nth(4).waitFor()
  })

  it('finds within the category that is open, not the whole section', async () => {
    const group = (name) => visible(page, '.tab-library .groups .button').filter({ hasText: name })
    await ok(page, group('Comedy'))
    const box = visible(page, '.tab-library input.find')
    assert.equal(await box.getAttribute('placeholder'), 'Find in Comedy')
    // A film of another category is not found from this one.
    await box.fill('harbour')
    await visible(page, '.tab-library .empty').waitFor()
    assert.match(await text(page, '.tab-library .empty'), /Nothing in Comedy matches “harbour”/)
    await box.fill('lantern')
    await page.waitForFunction(() => document.querySelectorAll('.tab-library .card-item').length === 1)
    assert.match(await text(page, '.tab-library .card-item'), /A Lantern at Sea/)
    // All is every category, and another category starts with nothing typed.
    await ok(page, group('All'))
    await visible(page, '.cards .card-item').nth(4).waitFor()
    assert.equal(await visible(page, '.tab-library input.find').inputValue(), '')
    await visible(page, '.tab-library input.find').fill('harbour')
    await page.waitForFunction(() => document.querySelectorAll('.tab-library .card-item').length === 1)
    assert.match(await text(page, '.tab-library .card-item'), /The Long Harbour/)
    await visible(page, '.tab-library input.find').fill('')
    await visible(page, '.cards .card-item').nth(4).waitFor()
  })

  it('opens a series into seasons and episodes, and offers the next one at the end', async () => {
    await ok(page, visible(page, '.cards .card-item').filter({ hasText: 'Harbour Lights' }))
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
    assert.equal(await page.locator('.deck .banner-text p').innerText(), 'Video club · Harbour Lights · Season 2')
    // Channel up is the next episode.
    await press(page, 'PageUp')
    await title(page, 'Episode 4')
    await moving(page)
    await press(page, 'PageDown')
    await title(page, 'Episode 3')
    await moving(page)
    // At its end nothing starts by itself: the next is offered, with the focus on it.
    await page.evaluate(() => {
      const v = document.querySelector('.deck video')
      v.currentTime = v.duration - 1
    })
    await page.locator('.deck .player-status .button.primary').waitFor({ timeout: 15_000 })
    assert.equal(await focused(page), 'Next: Episode 4')
    await shot(page, 'next-episode')
    await press(page, 'Enter')
    await title(page, 'Episode 4')
    await moving(page)
    // And after the last, back to the list.
    await page.evaluate(() => {
      const v = document.querySelector('.deck video')
      v.currentTime = v.duration - 1
    })
    await page.locator('.deck.idle').waitFor({ timeout: 15_000 })
    await visible(page, '.rows .row-item').first().waitFor()
    await press(page, 'Escape', 'Escape')
    await visible(page, '.cards').waitFor()
  })

  it('plays a radio station, and shows an empty shelf as one', async () => {
    await ok(page, visible(page, '.tab-library .chips .button').filter({ hasText: 'Radio' }))
    await visible(page, '.tab-library .rows .row-item').first().waitFor()
    await ok(page, visible(page, '.tab-library .rows .row-item').filter({ hasText: 'Harbour Radio' }))
    await moving(page)
    assert.equal(await nowPlaying(page), 'Harbour Radio')
    // Up is the next station, as it is the next channel.
    await press(page, 'ArrowUp')
    await title(page, 'Night Tide Jazz')
    await moving(page)
    await press(page, 'Escape')
    await page.locator('.deck.idle').waitFor()
    await ok(page, visible(page, '.tab-library .chips .button').filter({ hasText: 'Karaoke' }))
    await visible(page, '.tab-library .empty').waitFor()
    assert.match(await text(page, '.tab-library .empty'), /nothing here/)
  })

  it('finds channels by name or number, and films and series by name', async () => {
    await ok(page, visible(page, '.rail .tab').filter({ hasText: 'Search' }))
    const box = visible(page, '.tab-search input[type="search"]')
    await box.fill('202')
    await page.waitForFunction(() => document.querySelectorAll('.tab-search .rows .row-item').length === 1)
    assert.deepEqual(await visible(page, '.tab-search .rows .row-item strong').allInnerTexts(), ['Sport Two HD'])
    await box.fill('harbour')
    await visible(page, '.tab-search .cards .card-item').first().waitFor()
    assert.match(await text(page, '.tab-search'), /Harbour News 24[\s\S]*The Long Harbour[\s\S]*Harbour Lights/)
    await shot(page, 'search')
  })

  it('shows what was said to the portal, with the token cut short', async () => {
    await ok(page, visible(page, '.rail .tab').filter({ hasText: 'Settings' }))
    await ok(page, page.getByRole('button', { name: 'Diagnostics' }))
    await visible(page, '.diag-entry').first().waitFor()
    const all = await text(page, '.diag')
    assert.match(all, /get_ordered_list|get_all_channels|handshake/)
    assert.doesNotMatch(all, /Bearer [A-Za-z0-9]{20,}/)
    await press(page, 'Escape')
    await visible(page, '.settings').waitFor()
  })

  it('says what the portal says of the account', async () => {
    await visible(page, '.settings').waitFor()
    const settings = await text(page, '.settings')
    assert.match(settings, /Demo portal/)
    assert.match(settings, new RegExp(DEMO_MAC))
    assert.match(settings, /2027-06-30/)
    assert.match(settings, /not encrypted/)
    await shot(page, 'settings')
  })

  it('sets up a share to save to, which is tried before it is kept', async () => {
    await ok(page, page.getByRole('button', { name: 'Choose where to save' }))
    await ok(page, page.getByRole('button', { name: 'Fill in the demo share' }))
    assert.equal(await visible(page, 'input[name="sand-url"]').inputValue(), server.shareUrl)
    // A wrong password is the share's to turn away, and nothing is kept.
    await visible(page, 'input[name="sand-password"]').fill('not it')
    expectProblem(/502/)
    await ok(page, page.getByRole('button', { name: 'Save and test' }))
    await visible(page, '.settings .notice.bad').waitFor()
    assert.equal(await text(page, '.settings .notice.bad h2'), 'The share turned the password away')
    await ok(page, page.getByRole('button', { name: 'Fill in the demo share' }))
    await ok(page, page.getByRole('button', { name: 'Save and test' }))
    await visible(page, '.settings .good').waitFor()
    assert.match(await text(page, '.settings'), new RegExp(server.shareUrl))
    // The password went to the server and stays there.
    assert.doesNotMatch(await page.content(), /open sesame/)
    await shot(page, 'share')
  })

  it('saves a film at a held OK, and a whole series, having counted it up first', async () => {
    await ok(page, visible(page, '.rail .tab').filter({ hasText: 'Library' }))
    await ok(page, visible(page, '.tab-library .chips .button').filter({ hasText: 'Video club' }))
    await visible(page, '.cards .card-item').nth(4).waitFor()
    await visible(page, '.cards .card-item').filter({ hasText: 'A Lantern at Sea' }).first().focus()
    await hold(page, 'Enter')
    const dialog = page.getByRole('dialog', { name: 'Download' })
    await dialog.getByText('Every file sized.').waitFor()
    assert.match(await dialog.innerText(), /1\s*file/)
    assert.match(await dialog.innerText(), /383 KB/)
    assert.match(await dialog.innerText(), /To Cobalt\/Video club/)
    await shot(page, 'save')
    // The focus is on Download, so OK is all it takes.
    assert.equal(await focused(page), 'Download')
    await press(page, 'Enter')
    await page.locator('.toast').filter({ hasText: 'Queued to save' }).waitFor()
    await dialog.waitFor({ state: 'detached' })
    // Back on what was held.
    assert.match(await focused(page), /A Lantern at Sea/)

    await visible(page, '.cards .card-item').filter({ hasText: 'Harbour Lights' }).first().focus()
    await hold(page, 'Enter')
    await dialog.getByText('Every file sized.').waitFor()
    assert.equal(await focused(page), 'Download 8 files')
    await press(page, 'Enter')
    await page.locator('.toast').filter({ hasText: '8 files queued' }).waitFor()

    await ok(page, visible(page, '.rail .tab').filter({ hasText: 'Downloads' }))
    await page.waitForFunction(() => document.querySelectorAll('.screen:not([hidden]) .job.done').length === 9, null, { timeout: 30_000 })
    assert.match(await text(page, '.header'), /9 saved/)
    await shot(page, 'downloads')
    // They are on the share, whole, in folders as the library has them.
    assert.deepEqual(await server.stored('Cobalt/Video club/A Lantern at Sea (2022).mp4'), { status: 200, bytes: FILM_BYTES })
    assert.deepEqual(await server.stored('Cobalt/Video club/Harbour Lights/Season 2/Episode 4.mp4'), { status: 200, bytes: FILM_BYTES })
    await ok(page, page.getByRole('button', { name: 'Clear finished' }))
    await visible(page, '.empty').waitFor()
    await press(page, 'Escape')
  })

  it('records a channel at a held OK, until told to stop and keep it', async () => {
    await ok(page, visible(page, '.rail .tab').filter({ hasText: 'Live TV' }))
    await ok(page, visible(page, '.groups .button').filter({ hasText: /^All/ }))
    await ok(page, visible(page, '.channels .channel-main').filter({ hasText: 'Sport One' }))
    await moving(page)
    await hold(page, 'Enter')
    const dialog = page.getByRole('dialog', { name: 'Record' })
    await dialog.waitFor()
    assert.match(await dialog.innerText(), /Sport One/)
    await shot(page, 'record')
    await ok(page, dialog.getByRole('button', { name: 'Start recording' }))
    await page.locator('.toast').filter({ hasText: 'Recording Sport One until' }).waitFor()
    // The channel goes on playing: the recording is a stream of its own.
    await moving(page)
    await press(page, 'Escape')
    await page.locator('.deck.mini').waitFor()
    await ok(page, visible(page, '.preview .button'))
    await page.locator('.deck.idle').waitFor()

    await ok(page, visible(page, '.rail .tab').filter({ hasText: 'Downloads' }))
    await visible(page, '.job.running').waitFor()
    assert.match(await text(page, '.job.running'), /Recording · Recordings\/Sport One/)
    await page.waitForFunction(() => /[1-9]\d* (KB|MB) saved/.test(document.querySelector('.screen:not([hidden]) .job.running')?.textContent || ''), null, { timeout: 30_000 })
    await ok(page, page.getByRole('button', { name: 'Stop and keep' }))
    await visible(page, '.job.done').waitFor({ timeout: 30_000 })
    const line = await text(page, '.job.done')
    assert.match(line, /Recorded · /)
    const path = /Recordings\/Sport One [^\n]*\.ts/.exec(line)[0]
    const kept = await server.stored(`Cobalt/${path}`)
    assert.equal(kept.status, 200)
    assert.ok(kept.bytes > 50_000, `the recording on the share is ${kept.bytes} bytes`)
    await press(page, 'Escape')
    await ok(page, visible(page, '.rail .tab').filter({ hasText: 'Settings' }))
    await visible(page, '.settings').waitFor()
  })

  it('will not save a portal with a MAC that is not one', async () => {
    await ok(page, page.getByRole('button', { name: 'Edit this portal' }))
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
  let expectProblem

  before(async () => {
    server = await startServer()
    browser = await launch()
    ;({ page, problems, expect: expectProblem } = await openPage(browser, { viewport: { width: 390, height: 844 }, hasTouch: true, isMobile: true, deviceScaleFactor: shots ? 2 : 1 }))
    await page.goto(server.url)
  })
  after(async () => {
    await browser?.close()
    await server?.stop()
  })

  it('adds a portal by typing it in, the MAC on keys of its own', async () => {
    await page.getByRole('button', { name: 'Add a portal' }).tap()
    await visible(page, 'input[name="name"]').fill('Demo by hand')
    await visible(page, 'input[name="portalUrl"]').fill(server.demoUrl)
    // Typed or pasted any old way, it is set out as a MAC address.
    await visible(page, 'input[name="mac"]').fill('001a7900')
    assert.equal(await visible(page, 'input[name="mac"]').inputValue(), '00:1A:79:00:')
    for (const key of ['0', '0', '0', 'F', '⌫', '2']) await visible(page, '.hexpad .hex').filter({ hasText: key }).first().tap()
    assert.equal(await visible(page, 'input[name="mac"]').inputValue(), '00:1A:79:00:00:02')
    // Nothing a finger is to hit is smaller than a finger.
    const key = await visible(page, '.hexpad .hex').first().boundingBox()
    assert.ok(key.height >= 44, `a key is ${key.height}px high`)
    await shot(page, 'phone-editor')
    await visible(page, 'button[type="submit"]').tap()
    await page.getByRole('button', { name: /Demo by hand/ }).first().tap()
    await visible(page, '.tiles .tile').first().waitFor()
  })

  it('opens live TV on a wall of tiles, one to a category, two across', async () => {
    const titles = await visible(page, '.tiles .tile strong').allInnerTexts()
    assert.deepEqual(titles.slice(0, 3), ['All', '★ Favourites', 'Recent'])
    assert.ok(titles.includes('Sports'), `the portal's own categories are tiles too: ${titles}`)
    const boxes = await visible(page, '.tiles .tile').evaluateAll((els) => els.map((el) => {
      const b = el.getBoundingClientRect()
      return { x: b.x, y: b.y, w: b.width, h: b.height }
    }))
    assert.equal(boxes[0].y, boxes[1].y, 'the first two tiles are side by side')
    assert.ok(boxes[2].y > boxes[0].y, 'and the third starts the next row')
    for (const b of boxes) assert.ok(b.h >= 44 && b.w >= 44 && b.x + b.w <= 390, `a tile of ${b.w}×${b.h} at ${b.x}`)
    await shot(page, 'phone-wall')
    // A tile opens its channels, as tiles too, with the way back at the top.
    await tile(page, 'Sports').tap()
    await visible(page, '.channels.tiled .channel').first().waitFor()
    const names = await visible(page, '.channels .channel-main strong').allTextContents()
    assert.deepEqual(names, ['Sport One', 'Sport Two HD', 'Motor Racing'], 'only the category\'s channels')
    const stars = await visible(page, '.channels.tiled .star').evaluateAll((els) => els.map((el) => el.getBoundingClientRect()).map((b) => Math.min(b.width, b.height)))
    assert.ok(stars.every((side) => side >= 44), `a star is big enough to hit: ${stars}`)
    await shot(page, 'phone-channels')
    await page.getByRole('button', { name: 'Back to categories' }).tap()
    await tile(page, 'All').tap()
    await visible(page, '.channels.tiled .channel').nth(3).waitFor()
    assert.equal(await page.evaluate(() => document.documentElement.scrollWidth), 390)
  })

  it('shows the channels as a list for the asking, and as tiles again', async () => {
    await page.getByRole('button', { name: 'Show as a list' }).tap()
    await visible(page, '.channels:not(.tiled) .channel').first().waitFor()
    assert.equal(await page.evaluate(() => JSON.parse(localStorage.getItem('cobalt.view-channels'))), 'list')
    await page.getByRole('button', { name: 'Show as tiles' }).tap()
    await visible(page, '.channels.tiled .channel').first().waitFor()
  })

  it('has its sections along the bottom, and no horizontal scroll', async () => {
    const rail = await visible(page, '.rail').boundingBox()
    assert.ok(rail.y > 700, `the bar of sections should be at the bottom, not at y=${rail.y}`)
    assert.equal(await page.evaluate(() => document.documentElement.scrollWidth), 390)
    // Text that is typed into is big enough that Safari does not zoom in on it.
    await visible(page, '.rail .tab').filter({ hasText: 'Search' }).tap()
    const size = await visible(page, '.tab-search input').evaluate((el) => parseFloat(getComputedStyle(el).fontSize))
    assert.ok(size >= 16, `the search box's text is ${size}px`)
    await visible(page, '.rail .tab').filter({ hasText: 'Live TV' }).tap()
    await shot(page, 'phone-live')
  })

  it('plays a channel at a tap, with buttons to touch', async () => {
    await visible(page, '.channel-main').nth(3).tap()
    await moving(page)
    assert.equal(await nowPlaying(page), 'Sport One')
    await reveal(page)
    await page.getByRole('button', { name: 'Next channel' }).tap()
    await title(page, 'Sport Two HD')
    await moving(page)
    await reveal(page)
    await shot(page, 'phone-player')
  })

  it('goes on playing in a strip above the sections, until stopped', async () => {
    await reveal(page)
    await page.locator('.player-top').getByRole('button', { name: 'Back' }).tap()
    await visible(page, '.strip-player').waitFor()
    await page.locator('.deck.mini').waitFor()
    await moving(page)
    assert.match(await text(page, '.strip-player'), /Sport Two HD/)
    await shot(page, 'phone-strip')
    // A tap on the strip is the whole screen again.
    await visible(page, '.strip-main').tap()
    await page.locator('.deck.full').waitFor()
    await reveal(page)
    await page.locator('.player-top').getByRole('button', { name: 'Back' }).tap()
    // A still of the picture is kept while it plays, for the tiles.
    await page.waitForFunction(() => Object.keys(localStorage).some((k) => k.startsWith('cobalt.frame.')))
    await visible(page, '.strip-player').getByRole('button', { name: 'Stop' }).tap()
    await page.locator('.deck.idle').waitFor()
    // What was on last is offered there instead.
    assert.match(await text(page, '.strip-player'), /Sport Two HD/)
  })

  it('shows a still of what was watched last on its channel\'s tile, and on its category\'s', async () => {
    const stills = () => visible(page, '.channels.tiled .picture.shot img')
    await stills().first().waitFor()
    const watched = await visible(page, '.channels.tiled .channel').filter({ has: page.locator('.picture.shot') }).locator('strong').allTextContents()
    assert.ok(watched.includes('Sport Two HD'), `stills on ${watched}`)
    assert.match(await stills().first().getAttribute('src'), /^data:image\/jpeg/)
    assert.ok(await stills().first().evaluate((img) => img.complete && img.naturalWidth > 0 && img.naturalWidth <= 320), 'the still is a picture, tile-sized')
    assert.ok(await visible(page, '.channels.tiled .picture:not(.shot)').count() > 0, 'a channel never watched keeps its logo')
    await shot(page, 'phone-channel-stills')

    await page.getByRole('button', { name: 'Back to categories' }).tap()
    for (const name of ['All', 'Recent', 'Sports']) await tile(page, name).locator('.tile-shot').waitFor()
    assert.equal(await tile(page, 'News').locator('.tile-shot').count(), 0, 'nothing was watched in News')
    await shot(page, 'phone-wall-stills')
    await tile(page, 'All').tap()
  })

  it('stars a channel at a tap', async () => {
    await page.getByRole('button', { name: 'Add World Report to favourites' }).tap()
    await page.getByRole('button', { name: 'Remove World Report from favourites' }).waitFor()
  })

  it('pins a category at a long press on its tile, and opens the list that pins and hides', async () => {
    await page.getByRole('button', { name: 'Back to categories' }).tap()
    await longPress(page, tile(page, 'Sports'))
    await page.waitForFunction(() => document.querySelectorAll('.screen:not([hidden]) .tiles .tile strong')[3]?.textContent.includes('📌 Sports'))
    assert.match(await visible(page, '.tiles .tile strong').nth(3).innerText(), /📌 Sports/)
    await longPress(page, tile(page, 'Sports'))
    await page.waitForFunction(() => ![...document.querySelectorAll('.screen:not([hidden]) .tiles .tile strong')].some((el) => el.textContent.includes('📌')))
    await page.getByRole('button', { name: 'Pin & hide' }).tap()
    await visible(page, '.cats .cat-row').first().waitFor()
    await shot(page, 'phone-categories')
    await page.getByRole('button', { name: 'Back', exact: true }).tap()
    await tile(page, 'All').tap()
    await visible(page, '.channels').waitFor()
  })

  it('sets up the share with a thumb, and saves a film at a long press', async () => {
    await visible(page, '.rail .tab').filter({ hasText: 'Settings' }).tap()
    await page.getByRole('button', { name: 'Choose where to save' }).tap()
    const size = await visible(page, 'input[name="sand-url"]').evaluate((el) => parseFloat(getComputedStyle(el).fontSize))
    assert.ok(size >= 16, `the share address is typed at ${size}px`)
    await page.getByRole('button', { name: 'Fill in the demo share' }).tap()
    await page.getByRole('button', { name: 'Save and test' }).tap()
    await visible(page, '.settings .good').waitFor()

    // The library starts on its categories, as tiles; All is the first.
    await visible(page, '.rail .tab').filter({ hasText: 'Library' }).tap()
    await visible(page, '.tab-library .tiles .tile').nth(1).waitFor()
    await shot(page, 'phone-library-wall')
    await tile(page, 'All', '.tab-library').tap()
    await visible(page, '.tab-library .cards .card-item').first().waitFor()
    await shot(page, 'phone-library')
    const film = visible(page, '.tab-library .card-item, .tab-library .row-item').filter({ hasText: 'The Long Harbour' }).first()
    await film.waitFor()
    await longPress(page, film)
    const dialog = page.getByRole('dialog', { name: 'Download' })
    await dialog.getByText('Every file sized.').waitFor()
    // The dialog is no wider than the phone, and its button no smaller than a thumb.
    const box = await dialog.boundingBox()
    assert.ok(box.x >= 0 && box.x + box.width <= 390, `the dialog spans ${box.x} to ${box.x + box.width}`)
    const button = await dialog.getByRole('button', { name: 'Download', exact: true }).boundingBox()
    assert.ok(button.height >= 44, `Download is ${button.height}px high`)
    await page.locator('.toast').waitFor({ state: 'detached' })
    await shot(page, 'phone-save')
    await dialog.getByRole('button', { name: 'Download', exact: true }).tap()
    await dialog.waitFor({ state: 'detached' })
    // Lifting the finger did not open the film.
    await page.locator('.deck.idle').waitFor()

    // On a phone the downloads are a step from the library, not a tab of their own.
    await visible(page, '.button.chip.downloads').tap()
    await visible(page, '.job.done').waitFor({ timeout: 30_000 })
    assert.match(await text(page, '.job.done'), /The Long Harbour/)
    assert.deepEqual(await server.stored('Cobalt/Video club/The Long Harbour (2019).mp4'), { status: 200, bytes: FILM_BYTES })
    const remove = await visible(page, '.job.done .button').first().boundingBox()
    assert.ok(remove.height >= 44, `Remove is ${remove.height}px high`)
    assert.equal(await page.evaluate(() => document.documentElement.scrollWidth), 390)
    await shot(page, 'phone-downloads')
    await page.getByRole('button', { name: 'Back' }).tap()
  })

  it('records the channel on screen from a button, and stops it from the list', async () => {
    await visible(page, '.rail .tab').filter({ hasText: 'Live TV' }).tap()
    await visible(page, '.channel-main').filter({ hasText: 'World Report' }).tap()
    await moving(page)
    await reveal(page)
    await page.locator('.deck.full').getByRole('button', { name: '● Record' }).tap()
    const dialog = page.getByRole('dialog', { name: 'Record' })
    await dialog.waitFor()
    await page.locator('.toast').waitFor({ state: 'detached' })
    await shot(page, 'phone-record')
    await dialog.getByRole('button', { name: 'Start recording' }).tap()
    await page.locator('.toast').filter({ hasText: 'Recording World Report until' }).waitFor()
    await reveal(page)
    await page.locator('.player-top').getByRole('button', { name: 'Back' }).tap()
    await visible(page, '.strip-player').getByRole('button', { name: 'Stop' }).tap()
    await page.locator('.deck.idle').waitFor()

    await visible(page, '.rail .tab').filter({ hasText: 'Library' }).tap()
    // The chip counts what is under way.
    await visible(page, '.button.chip.downloads').filter({ hasText: '· 1' }).tap()
    await visible(page, '.job.running').getByRole('button', { name: 'Stop and keep' }).tap()
    await visible(page, '.job.done').nth(1).waitFor({ timeout: 30_000 })
    await page.getByRole('button', { name: 'Back' }).tap()
  })

  it('pauses, resumes and cancels every download from the top of the list', async () => {
    // The demo's films are saved in a moment, too soon to catch one under way, so the list
    // the page is shown is stood in for here. What it asks for at each tap goes to the server.
    const job = (title, state, more = {}) => ({
      id: title, profile: 'p', kind: 'file', state, title, path: `Video club/${title}.mp4`,
      bytes: 0, total: -1, rate: 0, error: '', retryable: true, createdAt: new Date().toISOString(), ...more,
    })
    let jobs = [job('One', 'running', { bytes: 1000, total: 4000 }), job('Two', 'queued')]
    const list = '**/api/transfers'
    await page.route(list, (route) => route.fulfill({ json: { jobs, share: { configured: true, url: '', folder: 'Cobalt' } } }))
    // Tapped, a button asks the server, which has nothing to do it to and says so with a 204.
    const tap = async (name, path) => {
      const button = page.getByRole('button', { name, exact: true })
      await button.waitFor()
      const box = await button.boundingBox()
      assert.ok(box.height >= 44, `${name} is ${box.height}px high`)
      const [answer] = await Promise.all([
        page.waitForResponse((r) => r.request().method() === 'POST' && new URL(r.url()).pathname === path),
        button.tap(),
      ])
      assert.equal(answer.status(), 204)
    }
    try {
      await visible(page, '.button.chip.downloads').tap()
      await visible(page, '.job.running').waitFor()
      assert.equal(await page.getByRole('button', { name: 'Resume all' }).count(), 0)
      assert.equal(await page.evaluate(() => document.documentElement.scrollWidth), 390)
      await shot(page, 'phone-downloads-all')

      jobs = [job('One', 'paused', { bytes: 1000, total: 4000 }), job('Two', 'paused')]
      await tap('Pause all', '/api/transfers/pause')
      await visible(page, '.job.paused').first().waitFor()
      assert.match(await text(page, '.header'), /2 paused/)
      assert.match(await visible(page, '.job.paused').filter({ hasText: 'One' }).innerText(), /Paused · /)
      assert.equal(await page.getByRole('button', { name: 'Pause all' }).count(), 0)
      // A paused download is not removed, only cancelled.
      assert.equal(await visible(page, '.job.paused').getByRole('button', { name: 'Remove' }).count(), 0)
      assert.equal(await visible(page, '.job.paused').getByRole('button', { name: 'Cancel', exact: true }).count(), 2)

      jobs = [job('One', 'running', { bytes: 1000, total: 4000 }), job('Two', 'queued')]
      await tap('Resume all', '/api/transfers/resume')
      await visible(page, '.job.running').waitFor()

      jobs = [job('One', 'cancelled'), job('Two', 'cancelled')]
      await tap('Cancel all', '/api/transfers/cancel')
      await visible(page, '.job.cancelled').first().waitFor()
      for (const name of ['Pause all', 'Resume all', 'Cancel all']) {
        assert.equal(await page.getByRole('button', { name, exact: true }).count(), 0, `${name} with nothing to do it to`)
      }
    } finally {
      await page.unroute(list)
    }
    await page.getByRole('button', { name: 'Back' }).tap()
  })

  it('changes to a folder on the server with a thumb, and saves a film into it', async () => {
    await visible(page, '.rail .tab').filter({ hasText: 'Settings' }).tap()
    await page.getByRole('button', { name: 'Change where to save' }).tap()
    const kind = page.getByRole('button', { name: 'A folder on the server' })
    assert.ok((await kind.boundingBox()).height >= 44, 'the kind of place is smaller than a thumb')
    await kind.tap()
    // A folder has a path and nothing else to ask for.
    assert.equal(await page.locator('input[name="sand-url"], input[name="sand-password"]').count(), 0)
    const path = visible(page, 'input[name="sand-path"]')
    const size = await path.evaluate((el) => parseFloat(getComputedStyle(el).fontSize))
    assert.ok(size >= 16, `the folder's path is typed at ${size}px`)
    // One that starts nowhere is turned away.
    await path.fill('Videos')
    expectProblem(/400/)
    await page.getByRole('button', { name: 'Save and test' }).tap()
    await visible(page, '.settings .notice.bad').waitFor()
    await path.fill(server.folder)
    await page.getByRole('button', { name: 'Save and test' }).tap()
    await visible(page, '.settings .good').waitFor()
    assert.match(await text(page, '.settings .good'), /written to the folder/)
    assert.ok((await text(page, '.settings')).includes(server.folder))
    assert.equal(await page.evaluate(() => document.documentElement.scrollWidth), 390)
    await shot(page, 'phone-folder')

    await visible(page, '.rail .tab').filter({ hasText: 'Library' }).tap()
    const film = visible(page, '.tab-library .card-item, .tab-library .row-item').filter({ hasText: 'A Lantern at Sea' }).first()
    await film.waitFor()
    await longPress(page, film)
    const dialog = page.getByRole('dialog', { name: 'Download' })
    await dialog.getByText('Every file sized.').waitFor()
    assert.ok((await dialog.innerText()).includes(`To ${server.folder}/Video club`), await dialog.innerText())
    await page.locator('.toast').waitFor({ state: 'detached' })
    await dialog.getByRole('button', { name: 'Download', exact: true }).tap()
    await dialog.waitFor({ state: 'detached' })
    const saved = 'Video club/A Lantern at Sea (2022).mp4'
    const deadline = Date.now() + 30_000
    while (server.inFolder(saved) !== FILM_BYTES) {
      assert.ok(Date.now() < deadline, `the film in the folder is ${server.inFolder(saved)} bytes`)
      await new Promise((r) => setTimeout(r, 100))
    }
  })

  it('goes back from a category of the library to the wall of them', async () => {
    await page.getByRole('button', { name: 'Back to categories' }).tap()
    await tile(page, 'Comedy', '.tab-library').tap()
    // What is typed is looked for in the category the tile opened.
    const box = visible(page, '.tab-library input.find')
    assert.equal(await box.getAttribute('placeholder'), 'Find in Comedy')
    await visible(page, '.tab-library .cards .card-item').nth(1).waitFor()
    await box.fill('lantern')
    await page.waitForFunction(() => document.querySelectorAll('.tab-library .card-item').length === 1)
    assert.match(await text(page, '.tab-library .card-item'), /A Lantern at Sea/)
    assert.match(await page.getByRole('button', { name: 'Back to categories' }).innerText(), /Comedy/)
  })

  it('opens the only portal there is without asking, and Settings has the way to the others', async () => {
    // A browser that has never opened a portal here: nothing says which was last.
    await page.evaluate(() => localStorage.removeItem('cobalt.profile'))
    await page.reload()
    await visible(page, '.rail .tab').filter({ hasText: 'Settings' }).tap()
    assert.match(await text(page, '.settings'), /Demo by hand/)
    await page.getByRole('button', { name: 'Other portals' }).tap()
    await page.getByRole('button', { name: 'Add a portal' }).waitFor()
    // Asked for, the list stays: it does not go straight back in.
    await page.waitForTimeout(600)
    assert.equal(await visible(page, '.rail').count(), 0)
  })

  it('never logged an error', () => {
    assert.deepEqual(problems, [])
  })
})

describe('in a browser that cannot be fed a stream, as an iPhone\'s cannot', () => {
  let server
  let browser
  let page
  let problems
  let itself = false

  before(async () => {
    server = await startServer()
    browser = await launch()
    ;({ page, problems } = await openPage(browser, { viewport: { width: 390, height: 844 }, hasTouch: true, isMobile: true }))
    // Safari on an iPhone: no Media Source Extensions, and HLS played by the
    // browser itself (which this Chromium does too).
    await page.addInitScript(() => {
      Object.defineProperty(window, 'MediaSource', { value: undefined })
      Object.defineProperty(window, 'ManagedMediaSource', { value: undefined })
      Object.defineProperty(navigator, 'vendor', { get: () => 'Apple Computer, Inc.' })
    })
    await page.goto(server.url)
    itself = await page.evaluate(() => document.createElement('video').canPlayType('application/vnd.apple.mpegurl') !== '')
  })
  after(async () => {
    await browser?.close()
    await server?.stop()
  })

  it('plays a raw transport stream, which the server cuts into HLS for it', async (t) => {
    if (!itself) return t.skip('this browser does not play HLS itself, as Safari does and Chrome has since 142')
    await page.getByRole('button', { name: 'Try the demo portal' }).tap()
    await tile(page, 'All').tap()
    await visible(page, '.channels .channel').first().waitFor()
    await visible(page, '.channels [data-channel="201"]').tap()
    const playing = await moving(page, 30_000)
    assert.equal(await nowPlaying(page), 'Sport One')
    assert.equal(playing.width, 426)
    const src = await page.evaluate(() => document.querySelector('.deck video').currentSrc)
    assert.match(src, /\/stream\/[^/]+\/index\.m3u8$/, 'the browser is playing a playlist itself')
    // And it goes on: a second look finds it further along.
    const then = (await video(page)).time
    await page.waitForFunction((t) => document.querySelector('.deck video').currentTime > t + 3, then, { timeout: 20_000 })
  })

  it('plays an HLS channel and a film itself too', async (t) => {
    if (!itself) return t.skip('this browser does not play HLS itself')
    await reveal(page)
    await page.locator('.deck.full').getByRole('button', { name: '■ Stop' }).tap()
    await page.locator('.deck.idle').waitFor()
    await visible(page, '.channels [data-channel="101"]').tap()
    await moving(page, 30_000)
    assert.equal(await nowPlaying(page), 'Harbour News 24')
    await reveal(page)
    await page.locator('.deck.full').getByRole('button', { name: '■ Stop' }).tap()
    await visible(page, '.rail .tab').filter({ hasText: 'Library' }).tap()
    await tile(page, 'All', '.tab-library').tap()
    await visible(page, '.cards .card-item').filter({ hasText: 'Salt and Iron' }).tap()
    const film = await moving(page, 30_000)
    assert.equal(Math.round(film.duration), 120)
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
