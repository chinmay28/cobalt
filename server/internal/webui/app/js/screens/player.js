// The player: a channel, a film, an episode, a track, or a programme the
// portal kept, full screen, with a banner that says what it is.
//
// There is no focus to move here: the remote's keys act at once. Up and Down
// change channel, Left and Right move through a film, OK shows the banner or
// pauses. Only when something has failed do buttons appear to choose between.

import { html, useEffect, useRef, useState } from '../view.js'
import { useApp, useSession, useActions, useNow, Button, Notice, Spinner, Bar } from '../ui.js'
import { Action } from '../keys.js'
import { Supervisor, Phase } from '../supervisor.js'
import { attach, mediaError } from '../playback.js'
import { playbackProblem } from '../messages.js'
import { clock, span, onNow, progress } from '../timetext.js'
import { useNumberEntry, NumberOverlay } from './live.js'

const BANNER_MS = 5000
const BACK_S = 10
const FORWARD_S = 30
const KEEP_EVERY_MS = 15_000
/** How long a channel must be rested on, when stepping through them, before it is asked for. */
const ZAP_PAUSE_MS = 350
/** How long the picture may stand still before the stream counts as dropped. */
const STALL_LIVE_MS = 15_000
const STALL_FILE_MS = 30_000

/** An item as it is kept and sent back: without the lists that hang off it. */
const bare = (item) => {
  const { numbered, opens, ...rest } = item
  return rest
}

/**
 * Plays `play`: `{ channel }`, `{ item }` or `{ catchup: programme, channel }`.
 * `channels` are what Up and Down step through from a channel; `queue` is
 * what follows an item, and what Up and Down step through for radio; `under`
 * is said beneath an item's title.
 */
export function Player({ play, channels = [], queue = [], under = '', active }) {
  const { api, nav, book, info, prefs } = useApp()
  const session = useSession()
  const [current, setCurrent] = useState(play)
  const [turn, setTurn] = useState(0)
  const [state, setState] = useState({ phase: Phase.OPENING, attempt: 0, error: null })
  const [blocked, setBlocked] = useState(false)
  const [waiting, setWaiting] = useState(false)
  const [paused, setPaused] = useState(false)
  const [time, setTime] = useState({ position: 0, length: 0 })
  // When the banner was last called for; 0 when it has been put away.
  const [banner, setBanner] = useState(() => Date.now())
  const [resumed, setResumed] = useState(0)
  const [epg, setEpg] = useState([])
  const now = useNow(15_000)
  const video = useRef(null)
  const tuned = useRef(false)

  const profile = session ? session.profile : null
  const { channel, item, catchup } = current
  const isChannel = !!channel && !catchup
  const live = isChannel || (!!item && !!(info.sections.find((s) => s.id === item.section) || {}).live)
  const key = catchup ? `p:${catchup.id}` : channel ? `c:${channel.id}` : `i:${item.id}`
  const title = catchup ? catchup.title : channel ? channel.name : item.name
  const beneath = catchup ? `${channel ? `${channel.name} · ` : ''}${clock(catchup.start)}–${clock(catchup.end)}` : item ? under : ''

  // --- playing it ---

  useEffect(() => {
    if (!profile) return undefined
    const el = video.current
    const request = catchup ? { catchup: catchup.id } : channel ? { channel: channel.id } : { item: bare(item) }
    const kept = item && !live ? book.position(profile.id, item.id) : null
    let position = kept ? kept / 1000 : 0
    let engine = null
    let moved = { at: Date.now(), time: -1 }
    let started = false
    setResumed(kept || 0)
    setTime({ position: position * 1000, length: 0 })
    setBlocked(false)
    setPaused(false)
    setWaiting(false)
    setBanner(Date.now())

    const keep = () => {
      if (!item || live || !started) return
      book.left(profile.id, bare(item), el.currentTime * 1000, (Number.isFinite(el.duration) ? el.duration : 0) * 1000, under)
    }
    const supervisor = new Supervisor({
      live,
      open: () => api.play(profile.id, request),
      load: (ticket) => {
        moved = { at: Date.now(), time: -1 }
        engine = attach(el, ticket, {
          live,
          startAt: live ? 0 : position,
          onDropped: (why) => supervisor.dropped(why),
          onBlocked: () => setBlocked(true),
        })
      },
      unload: (ticket) => {
        if (engine) engine.detach()
        engine = null
        api.release(ticket.id)
      },
      onState: setState,
    })

    const on = {
      playing: () => {
        // On the air: now it counts as watched.
        if (!started && isChannel) session.watched(channel.id)
        started = true
        setBlocked(false)
        setWaiting(false)
        supervisor.playing()
      },
      waiting: () => setWaiting(true),
      pause: () => setPaused(true),
      play: () => setPaused(false),
      timeupdate: () => {
        if (!engine) return
        position = el.currentTime
        setTime({ position: el.currentTime * 1000, length: (Number.isFinite(el.duration) ? el.duration : 0) * 1000 })
      },
      ended: () => {
        if (!engine) return
        // Left at its very end: next time it starts from the top.
        if (item && !live) book.left(profile.id, bare(item), el.duration * 1000, el.duration * 1000, under)
        started = false
        position = 0
        supervisor.ended()
      },
      error: () => {
        if (engine) supervisor.dropped(mediaError(el))
      },
    }
    for (const [name, fn] of Object.entries(on)) el.addEventListener(name, fn)

    // A stream can stop arriving without anything saying so.
    const watch = setInterval(() => {
      if (!engine || el.paused) {
        moved.at = Date.now()
        return
      }
      if (el.currentTime !== moved.time) {
        moved = { at: Date.now(), time: el.currentTime }
        return
      }
      if (Date.now() - moved.at > (live ? STALL_LIVE_MS : STALL_FILE_MS)) {
        moved.at = Date.now()
        supervisor.dropped(started ? 'The stream stalled' : 'Nothing arrived from the stream')
      }
    }, 2000)
    const keeper = setInterval(keep, KEEP_EVERY_MS)

    // Stepping through channels on the way to another, each is in hand for
    // a moment only: none is asked for until the stepping stops.
    const begin = setTimeout(() => supervisor.start(), tuned.current ? ZAP_PAUSE_MS : 0)
    tuned.current = true
    return () => {
      clearTimeout(begin)
      keep()
      clearInterval(watch)
      clearInterval(keeper)
      for (const [name, fn] of Object.entries(on)) el.removeEventListener(name, fn)
      supervisor.stop()
    }
  }, [key, turn, profile && profile.id])

  // What follows the end of an episode or a track; after the last, back.
  useEffect(() => {
    if (state.phase !== Phase.ENDED) return
    const next = item ? queue[queue.findIndex((i) => i.id === item.id) + 1] : null
    if (next) {
      nav.toast(`Next: ${next.name}`)
      setCurrent({ item: next })
    } else if (active) {
      nav.back()
    }
  }, [state.phase])

  // --- what is on, for a channel's banner ---

  useEffect(() => {
    setEpg([])
    if (!isChannel || !profile) return undefined
    let live = true
    const ask = () => api.epgNow(profile.id, channel.id).then((list) => live && setEpg(list), () => {})
    ask()
    const timer = setInterval(ask, 5 * 60_000)
    return () => {
      live = false
      clearInterval(timer)
    }
  }, [key])

  // --- the banner comes and goes ---

  const failed = state.phase === Phase.FAILED
  const playing = state.phase === Phase.PLAYING
  const pinned = !playing || paused || blocked || (live && !!item)
  useEffect(() => {
    if (!banner || pinned) return undefined
    const timer = setTimeout(() => setBanner(0), BANNER_MS)
    return () => clearTimeout(timer)
  }, [banner, pinned])
  const show = () => setBanner(Date.now())
  const toggleBanner = () => setBanner((b) => (b ? 0 : Date.now()))

  // --- what the remote does ---

  const step = (by) => {
    const list = isChannel ? channels : live && item ? queue : []
    const at = list.findIndex((x) => x.id === (isChannel ? channel.id : item.id))
    if (at < 0 || list.length < 2) return
    const next = list[(at + by + list.length) % list.length]
    setCurrent(isChannel ? { channel: next } : { item: next })
  }
  const seekTo = (seconds) => {
    const el = video.current
    if (live || !el || !Number.isFinite(el.duration)) return
    el.currentTime = Math.min(Math.max(0, seconds), Math.max(0, el.duration - 1))
    show()
  }
  const seekBy = (seconds) => seekTo(video.current.currentTime + seconds)
  const togglePause = () => {
    const el = video.current
    if (live) return show()
    if (el.paused) el.play().catch(() => {})
    else el.pause()
    return show()
  }
  const unblock = () => video.current.play().then(() => setBlocked(false), () => {})
  const lastChannel = () => {
    if (!isChannel) return
    const id = prefs.previous(profile.id, channel.id)
    const all = (session.live.data && session.live.data.channels) || channels
    const to = all.find((c) => c.id === id)
    if (to) setCurrent({ channel: to })
  }
  const retry = () => setTurn((t) => t + 1)
  const fullscreen = () => {
    if (document.fullscreenElement) document.exitFullscreen()
    else document.documentElement.requestFullscreen().catch(() => {})
  }

  const [digits, pushDigit] = useNumberEntry((n) => {
    const all = (session.live.data && session.live.data.channels) || channels
    const to = all.find((c) => c.number === n)
    if (to) setCurrent({ channel: to })
    else nav.toast(`No channel ${n}`)
  })

  useActions(active, ({ action, digit }) => {
    switch (action) {
      case Action.CHANNEL_UP:
        step(1)
        return true
      case Action.CHANNEL_DOWN:
        step(-1)
        return true
      case Action.LAST_CHANNEL:
        lastChannel()
        return true
      case Action.DIGIT:
        if (isChannel) pushDigit(digit)
        // On a film, as elsewhere: 0 is the start, 5 is half-way.
        else if (!live && time.length > 0) seekTo((time.length / 1000) * (digit / 10))
        return true
      case Action.MENU:
        if (isChannel) session.toggleFavourite(channel.id)
        return true
      case Action.BACK:
        return false
      default:
    }
    // With a failure on the screen, the arrows and OK are for its buttons.
    if (failed || blocked) return false
    switch (action) {
      case Action.UP:
        if (live) step(1)
        else show()
        return true
      case Action.DOWN:
        if (live) step(-1)
        else setBanner(0)
        return true
      case Action.LEFT: case Action.REWIND:
        seekBy(-BACK_S)
        return true
      case Action.RIGHT: case Action.FAST_FORWARD:
        seekBy(FORWARD_S)
        return true
      case Action.SELECT:
        if (live) toggleBanner()
        else togglePause()
        return true
      case Action.PLAY_PAUSE:
        togglePause()
        return true
      case Action.PLAY:
        if (!live) video.current.play().catch(() => {})
        return true
      case Action.PAUSE:
        if (!live) video.current.pause()
        return true
      case Action.INFO:
        toggleBanner()
        return true
      default:
        return true
    }
  })

  if (!profile) return null

  const onAir = onNow(epg, now)
  const next = onAir ? epg.find((p) => p.start >= onAir.end) : epg.find((p) => p.start > now)
  const favourite = isChannel && session.favourites.has(channel.id)
  const problem = failed ? playbackProblem(state.error, live) : null
  const quiet = { tabindex: '-1' }

  return html`<div class=${`player ${banner || pinned ? 'with-banner' : ''}`} onPointerDown=${show}>
    <video ref=${video} playsinline preload="auto"></video>

    ${!failed && !blocked && (state.phase === Phase.OPENING || state.phase === Phase.RETRYING || (playing && waiting)) && html`<div class="player-status">
      <${Spinner}>${state.phase === Phase.RETRYING
        ? `Reconnecting… (try ${state.attempt} of 3)`
        : playing ? 'Buffering…' : live ? 'Tuning…' : 'Opening…'}<//>
    </div>`}

    ${blocked && !failed && html`<div class="player-status">
      <${Button} kind="primary" first onPress=${unblock}>▶ Play<//>
    </div>`}

    ${failed && html`<div class="player-status">
      <${Notice} title=${problem.title} body=${problem.body} tone="bad">
        <${Button} kind="primary" first onPress=${retry}>Try again<//>
        <${Button} onPress=${nav.back}>Back<//>
      <//>
    </div>`}

    <div class="banner" aria-hidden=${banner || pinned ? 'false' : 'true'}>
      <div class="banner-main">
        ${isChannel && html`<span class="banner-number">${channel.number || ''}</span>`}
        <div class="banner-text">
          <h1>${title}${favourite ? html` <span class="star on">★</span>` : ''}</h1>
          ${isChannel
            ? html`<p class="banner-now">${onAir
                ? html`<strong>${onAir.title}</strong><span class="muted"> · ${clock(onAir.start)}–${clock(onAir.end)}</span>`
                : html`<span class="muted">No guide for this channel</span>`}</p>
              ${onAir && html`<${Bar} value=${progress(onAir, now)} />`}
              ${next && html`<p class="muted small">Next: ${next.title} · ${clock(next.start)}</p>`}`
            : html`${beneath && html`<p class="muted">${beneath}</p>`}
              ${!live && html`<div class="seek">
                <span>${span(time.position)}</span>
                <button type="button" class="seek-bar" ...${quiet} aria-label="Seek" onClick=${(e) => {
                  const box = e.currentTarget.getBoundingClientRect()
                  if (time.length > 0) seekTo((time.length / 1000) * ((e.clientX - box.left) / box.width))
                }}><${Bar} value=${time.length > 0 ? time.position / time.length : 0} /></button>
                <span>${time.length > 0 ? span(time.length) : '–:––'}</span>
              </div>`}
              ${resumed > 0 && time.position < resumed + 20_000 && html`<p class="muted small">Picked up where it was left, at ${span(resumed)}. Press 0 to start again.</p>`}`}
        </div>
        <span class="clock">${clock(now)}</span>
      </div>
      <div class="banner-buttons">
        ${isChannel || (live && queue.length > 1)
          ? html`<button type="button" class="button touch" ...${quiet} onClick=${() => step(-1)} aria-label="Previous channel">▼</button>
            <button type="button" class="button touch" ...${quiet} onClick=${() => step(1)} aria-label="Next channel">▲</button>`
          : ''}
        ${isChannel && html`<button type="button" class="button touch" ...${quiet} onClick=${() => session.toggleFavourite(channel.id)}
          aria-label=${favourite ? 'Remove from favourites' : 'Add to favourites'}>${favourite ? '★' : '☆'}</button>`}
        ${!live && html`<button type="button" class="button touch" ...${quiet} onClick=${() => seekTo(0)} aria-label="Start again">⏮</button>
          <button type="button" class="button touch" ...${quiet} onClick=${() => seekBy(-BACK_S)} aria-label="Back ten seconds">−10</button>
          <button type="button" class="button touch" ...${quiet} onClick=${togglePause} aria-label=${paused ? 'Play' : 'Pause'}>${paused ? '▶' : '❚❚'}</button>
          <button type="button" class="button touch" ...${quiet} onClick=${() => seekBy(FORWARD_S)} aria-label="Forward thirty seconds">+30</button>`}
        ${document.fullscreenEnabled && html`<button type="button" class="button touch" ...${quiet} onClick=${fullscreen} aria-label="Full screen">⛶</button>`}
        <button type="button" class="button touch" ...${quiet} onClick=${nav.back} aria-label="Close">✕</button>
      </div>
      <p class="keys-hint">${isChannel
        ? '▲▼ channel · OK info · MENU favourite · 0–9 channel number · L last channel'
        : live ? '▲▼ station · BACK close' : '◀ −10 s · ▶ +30 s · OK pause · 0–9 jump · BACK close'}</p>
    </div>
    <${NumberOverlay} digits=${digits} />
  </div>`
}
