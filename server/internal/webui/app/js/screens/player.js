// What is playing: a channel, a film, an episode, a track, or a programme
// the portal kept. Full, it is the whole screen, with a banner that says
// what it is; small, it is only the picture, set over the place a screen
// leaves for it (`data-deck-slot`), and the screens say the rest.
//
// There is one <video>, kept for as long as the page is open: an iPhone
// lets a page start sound only on an element that a finger has started
// before, so the element is started once, under the first tap anywhere.
//
// Full, the remote's keys act at once, with no focus to move: Up and Down
// change channel, Left and Right move through a film, OK shows the banner
// or pauses. Only when there is something to choose between (a failure, the
// episodes either side, what to do at the end) do buttons take the focus.

import { html, useEffect, useRef, useState } from '../view.js'
import { useApp, useSession, useActions, useNow, Button, Notice, Spinner, Bar, Picture } from '../ui.js'
import { Action } from '../keys.js'
import { Supervisor, Phase } from '../supervisor.js'
import { attach, mediaError } from '../playback.js'
import { capabilities, wantsHls } from '../engine.js'
import { around } from '../episodes.js'
import { staysOn } from '../deck.js'
import { still } from '../frames.js'
import { KeyHold } from '../hold.js'
import { playbackProblem } from '../messages.js'
import { clock, span, onNow, progress, remaining } from '../timetext.js'
import { focus, first, next as nextFocus } from '../spatial.js'
import { useNumberEntry, NumberOverlay } from './live.js'
import { RecordDialog } from './save.js'

const BANNER_MS = 5000
const BACK_S = 10
const FORWARD_S = 30
const KEEP_EVERY_MS = 15_000
/** How long a channel must be rested on, when stepping through them, before it is asked for. */
const ZAP_PAUSE_MS = 350
/** How long the picture may stand still before the stream counts as dropped. */
const STALL_LIVE_MS = 15_000
/** A channel that has yet to show a picture is given longer: one cut into HLS for a phone takes three key frames to begin. */
const START_LIVE_MS = 30_000
const STALL_FILE_MS = 30_000
/** How far a finger must travel up or down the picture to change channel. */
const SWIPE_PX = 70

/** An item as it is kept and sent back: without the lists that hang off it. */
const bare = (item) => {
  const { numbered, opens, ...rest } = item
  return rest
}

const initials = (name) => name.split(/\s+/).filter(Boolean).slice(0, 2).map((w) => w[0]).join('').toUpperCase()
const NO_NEIGHBOURS = Object.freeze({ previous: null, next: null })

export function Player({ active }) {
  const { api, nav, book, info, prefs, deck, frames } = useApp()
  const session = useSession()
  const cur = deck.current
  const full = !!cur && deck.full
  const play = cur ? cur.play : null
  const channels = cur ? cur.channels : []
  const queue = cur ? cur.queue : []
  const under = cur ? cur.under : ''

  const [turn, setTurn] = useState(0)
  const [state, setState] = useState({ phase: Phase.IDLE, attempt: 0, error: null })
  const [blocked, setBlocked] = useState(false)
  const [waiting, setWaiting] = useState(false)
  const [paused, setPaused] = useState(false)
  const [time, setTime] = useState({ position: 0, length: 0 })
  // When the banner was last called for; 0 when it has been put away.
  const [banner, setBanner] = useState(0)
  const [resumed, setResumed] = useState(0)
  const [epg, setEpg] = useState([])
  const [around_, setAround] = useState(NO_NEIGHBOURS)
  // Which buttons have the focus to move between: '', 'episodes' or 'ended'.
  const [panel, setPanel] = useState('')
  const [recording, setRecording] = useState(false)
  const [targets, setTargets] = useState(false)
  const now = useNow(15_000)
  const video = useRef(null)
  const root = useRef(null)
  const panelBox = useRef(null)
  const tuned = useRef(0)
  const retryRef = useRef(null)

  const profile = session ? session.profile : null
  const channel = play ? play.channel : null
  const item = play ? play.item : null
  const catchup = play ? play.catchup : null
  const isChannel = staysOn(play)
  const live = isChannel || (!!item && !!(info.sections.find((s) => s.id === item.section) || {}).live)
  const key = !play ? '' : catchup ? `p:${catchup.id}` : channel ? `c:${channel.id}` : `i:${item.id}`
  const title = !play ? '' : catchup ? catchup.title : channel ? channel.name : item.name
  const beneath = catchup ? `${channel ? `${channel.name} · ` : ''}${clock(catchup.start)}–${clock(catchup.end)}` : item ? under : ''

  // The portal was closed with something on: it goes with the portal.
  useEffect(() => {
    if (!session && deck.current) deck.stop()
  }, [session])

  // --- the one <video>, started once under a finger ---

  useEffect(() => {
    const el = video.current
    let done = false
    const unlock = () => {
      if (done) return
      done = true
      removeEventListener('touchend', unlock, true)
      removeEventListener('click', unlock, true)
      removeEventListener('keydown', unlock, true)
      // With something on already it needs no unlocking, and must not be
      // started behind the back of whoever paused it.
      if (el.getAttribute('src') || el.srcObject || el.dataset.busy) return
      const started = el.play()
      if (started) started.catch(() => {})
    }
    addEventListener('touchend', unlock, true)
    addEventListener('click', unlock, true)
    addEventListener('keydown', unlock, true)
    return () => {
      removeEventListener('touchend', unlock, true)
      removeEventListener('click', unlock, true)
      removeEventListener('keydown', unlock, true)
    }
  }, [])

  // Where this picture can be sent: an Apple TV, a Chromecast.
  useEffect(() => {
    const el = video.current
    const onApple = (event) => setTargets(event.availability === 'available')
    el.addEventListener('webkitplaybacktargetavailabilitychanged', onApple)
    let watching = null
    if (el.remote && typeof el.remote.watchAvailability === 'function' && !el.webkitShowPlaybackTargetPicker) {
      el.remote.watchAvailability((available) => setTargets(available)).then((id) => {
        watching = id
      }, () => {})
    }
    return () => {
      el.removeEventListener('webkitplaybacktargetavailabilitychanged', onApple)
      if (watching !== null) el.remote.cancelWatchAvailability(watching).catch(() => {})
    }
  }, [])
  const sendElsewhere = () => {
    const el = video.current
    if (el.webkitShowPlaybackTargetPicker) el.webkitShowPlaybackTargetPicker()
    else if (el.remote) el.remote.prompt().catch(() => {})
  }

  // --- playing it ---

  useEffect(() => {
    if (!profile || !play) {
      setState({ phase: Phase.IDLE, attempt: 0, error: null })
      return undefined
    }
    const el = video.current
    // What it is called goes along, for the VPS's record of what was watched.
    const asked = catchup
      ? { catchup: catchup.id, title: catchup.title || '', under: channel ? channel.name : '' }
      : channel ? { channel: channel.id } : { item: bare(item), under: under || '' }
    // A browser that plays HLS itself and nothing rawer is sent channels as HLS.
    const request = wantsHls(capabilities(window, el)) ? { ...asked, hls: true } : asked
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
    setPanel('')
    setBanner(Date.now())
    el.dataset.busy = '1'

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
      if (Date.now() - moved.at > (live ? (started ? STALL_LIVE_MS : START_LIVE_MS) : STALL_FILE_MS)) {
        moved.at = Date.now()
        supervisor.dropped(started ? 'The stream stalled' : 'Nothing arrived from the stream')
      }
    }, 2000)
    const keeper = setInterval(keep, KEEP_EVERY_MS)

    // A phone that was put away comes back to a stream that has gone stale:
    // ask again at once rather than wait to notice.
    const onShown = () => {
      if (!document.hidden && live && started && engine && (el.paused || el.readyState < 3) && retryRef.current) retryRef.current()
    }
    document.addEventListener('visibilitychange', onShown)

    // Stepping through channels on the way to another, each is in hand for
    // a moment only: none is asked for until the stepping stops.
    const again = tuned.current === cur.key
    tuned.current = cur.key
    const begin = setTimeout(() => supervisor.start(), again ? ZAP_PAUSE_MS : 0)
    return () => {
      clearTimeout(begin)
      keep()
      clearInterval(watch)
      clearInterval(keeper)
      document.removeEventListener('visibilitychange', onShown)
      for (const [name, fn] of Object.entries(on)) el.removeEventListener(name, fn)
      supervisor.stop()
      delete el.dataset.busy
    }
  }, [cur && cur.key, key, turn, profile && profile.id])

  // The screens that show what is playing small are told how it is doing.
  useEffect(() => {
    if (cur) deck.report({ phase: state.phase, blocked })
  }, [state.phase, blocked, cur && cur.key])

  // --- what is either side of an episode ---

  useEffect(() => {
    setAround(NO_NEIGHBOURS)
    if (!item || live || !profile) return undefined
    let wanted = true
    around(item, {
      shown: cur.shown,
      shownComplete: cur.shownComplete,
      fetch: (query, page) => api.items(profile.id, query, page),
    }).then((found) => wanted && setAround(found), () => {})
    return () => {
      wanted = false
    }
  }, [key, profile && profile.id])

  // At the end: the next episode is offered, one press away, and nothing
  // starts by itself. With nothing to follow, it closes.
  useEffect(() => {
    if (state.phase !== Phase.ENDED) return
    if (around_.next) setPanel('ended')
    else deck.stop()
  }, [state.phase])

  // --- what is on, for a channel's banner ---

  useEffect(() => {
    setEpg([])
    if (!isChannel || !profile) return undefined
    let wanted = true
    const ask = () => api.epgNow(profile.id, channel.id).then((list) => wanted && setEpg(list), () => {})
    ask()
    const timer = setInterval(ask, 5 * 60_000)
    return () => {
      wanted = false
      clearInterval(timer)
    }
  }, [key, profile && profile.id])

  // --- a still of a channel, for its tile the next time ---

  // Soon after the picture comes, then every half minute, and once more as
  // the channel is left: the last of them is what the tile shows.
  useEffect(() => {
    if (!isChannel || !profile || state.phase !== Phase.PLAYING) return undefined
    const keep = () => {
      const url = still(video.current)
      if (url) frames.set(profile.id, channel.id, url)
    }
    const first = setTimeout(keep, 2500)
    const timer = setInterval(keep, 30_000)
    return () => {
      clearTimeout(first)
      clearInterval(timer)
      keep()
    }
  }, [key, profile && profile.id, state.phase])

  // --- small: the picture sits over the place a screen leaves for it ---

  useEffect(() => {
    const box = root.current
    if (!cur || full) {
      box.style.cssText = ''
      return undefined
    }
    const place = () => {
      let best = null
      for (const slot of document.querySelectorAll('[data-deck-slot]')) {
        const r = slot.getBoundingClientRect()
        if (r.width < 8 || r.height < 8) continue
        if (!best || r.width * r.height > best.width * best.height) best = r
      }
      if (!best) {
        box.style.cssText = 'visibility:hidden'
        return
      }
      box.style.cssText = `left:${best.left}px;top:${best.top}px;width:${best.width}px;height:${best.height}px`
    }
    place()
    const timer = setInterval(place, 200)
    addEventListener('resize', place)
    return () => {
      clearInterval(timer)
      removeEventListener('resize', place)
    }
  }, [!!cur, full])

  // --- the banner comes and goes ---

  const failed = state.phase === Phase.FAILED
  const playing = state.phase === Phase.PLAYING
  const pinned = !playing || paused || blocked || !!panel || recording || (live && !!item)
  useEffect(() => {
    if (!banner || pinned) return undefined
    const timer = setTimeout(() => setBanner(0), BANNER_MS)
    return () => clearTimeout(timer)
  }, [banner, pinned])
  const show = () => setBanner(Date.now())
  const toggleBanner = () => setBanner((b) => (b ? 0 : Date.now()))
  // Made full, it says what it is.
  useEffect(() => {
    if (full) show()
    else {
      setPanel('')
      setRecording(false)
    }
  }, [full])

  // The buttons of a panel take the focus when it opens.
  useEffect(() => {
    if (panel && panelBox.current) focus(first(panelBox.current))
    else if (!panel && full && document.activeElement && root.current.contains(document.activeElement)) document.activeElement.blur()
  }, [panel])

  // --- what the remote, a finger and the lock screen can do ---

  const step = (by) => {
    const list = isChannel ? channels : live && item ? queue : []
    const at = list.findIndex((x) => x.id === (isChannel ? channel.id : item.id))
    if (at < 0 || list.length < 2) return
    const to = list[(at + by + list.length) % list.length]
    deck.retune(isChannel ? { channel: to } : { item: to })
  }
  const episode = (to) => {
    if (to) deck.retune({ item: to })
  }
  const seekTo = (seconds) => {
    const el = video.current
    if (live || !el || !Number.isFinite(el.duration)) return
    el.currentTime = Math.min(Math.max(0, seconds), Math.max(0, el.duration - 1))
    show()
  }
  const seekBy = (seconds) => seekTo(video.current.currentTime + seconds)
  const retry = () => setTurn((t) => t + 1)
  retryRef.current = retry
  const togglePause = () => {
    const el = video.current
    show()
    if (!el.paused) return el.pause()
    // A channel that was paused is behind the times: it is tuned again.
    if (live) return retry()
    return el.play().catch(() => {})
  }
  const unblock = () => video.current.play().then(() => setBlocked(false), () => {})
  const lastChannel = () => {
    if (!isChannel) return
    const id = prefs.previous(profile.id, channel.id)
    const all = (session.live.data && session.live.data.channels) || channels
    const to = all.find((c) => c.id === id)
    if (to) deck.retune({ channel: to })
    else nav.toast('No other channel has been on yet')
  }
  const again = () => {
    setPanel('')
    setTurn((t) => t + 1)
  }
  const fullscreen = () => {
    const el = video.current
    if (document.fullscreenElement) document.exitFullscreen()
    else if (document.fullscreenEnabled) document.documentElement.requestFullscreen().catch(() => {})
    // An iPhone fills the screen with a video, and with nothing else.
    else if (el.webkitEnterFullscreen) el.webkitEnterFullscreen()
  }
  const canFill = typeof document !== 'undefined' && (document.fullscreenEnabled || (video.current && !!video.current.webkitEnterFullscreen))
  const toGuide = () => {
    deck.back()
    session.show('guide', { channelId: channel.id })
  }
  const toCategories = () => nav.push('categories', { scope: 'itv' })

  const [digits, pushDigit] = useNumberEntry((n) => {
    const all = (session.live.data && session.live.data.channels) || channels
    const to = all.find((c) => c.number === n)
    if (to) deck.retune({ channel: to })
    else nav.toast(`No channel ${n}`)
  })

  // The phone's lock screen and a headset's buttons.
  useEffect(() => {
    const media = navigator.mediaSession
    if (!media || !play || typeof MediaMetadata === 'undefined') return undefined
    media.metadata = new MediaMetadata({
      title,
      artist: isChannel ? (onNow(epg, Date.now()) || {}).title || 'Cobalt TV' : beneath || 'Cobalt TV',
      artwork: [{ src: '/icons/icon-512.png', sizes: '512x512', type: 'image/png' }],
    })
    const set = (name, fn) => {
      try {
        media.setActionHandler(name, fn)
      } catch {
        // Not one this browser knows.
      }
    }
    const stepping = isChannel || (live && queue.length > 1)
    set('play', () => togglePause())
    set('pause', () => video.current.pause())
    set('previoustrack', stepping ? () => step(-1) : around_.previous ? () => episode(around_.previous) : null)
    set('nexttrack', stepping ? () => step(1) : around_.next ? () => episode(around_.next) : null)
    set('seekbackward', live ? null : () => seekBy(-BACK_S))
    set('seekforward', live ? null : () => seekBy(FORWARD_S))
    return () => {
      media.metadata = null
    }
  }, [key, epg, around_])

  const okKey = useRef(null)
  if (!okKey.current) okKey.current = new KeyHold()
  useEffect(() => {
    const up = (event) => okKey.current.up(event.key || event.keyCode)
    addEventListener('keyup', up)
    return () => {
      removeEventListener('keyup', up)
      okKey.current.cancel()
    }
  }, [])

  useActions(active, ({ action, digit }, event) => {
    switch (action) {
      case Action.CHANNEL_UP:
        if (live) step(1)
        else episode(around_.next)
        return true
      case Action.CHANNEL_DOWN:
        if (live) step(-1)
        else episode(around_.previous)
        return true
      case Action.LAST_CHANNEL:
        lastChannel()
        return true
      case Action.GUIDE:
        if (isChannel) toGuide()
        return true
      case Action.DIGIT:
        if (isChannel) pushDigit(digit)
        // On a film, as elsewhere: 0 is the start, 5 is half-way.
        else if (!live && time.length > 0) seekTo((time.length / 1000) * (digit / 10))
        return true
      case Action.MENU:
        if (isChannel) toCategories()
        else show()
        return true
      case Action.BACK:
        if (panel === 'episodes') {
          setPanel('')
          return true
        }
        return false
      default:
    }
    // With something to choose between on the screen, the arrows and OK are
    // for its buttons.
    if (failed || blocked || panel) {
      if (panel === 'episodes' && action === Action.UP && !nextFocus(Action.UP)) {
        setPanel('')
        return true
      }
      return false
    }
    switch (action) {
      case Action.UP:
        if (live) step(1)
        else show()
        return true
      case Action.DOWN:
        if (live) step(-1)
        else if (around_.previous || around_.next) setPanel('episodes')
        else setBanner(0)
        return true
      case Action.LEFT:
        seekBy(-BACK_S)
        return true
      case Action.RIGHT:
        seekBy(FORWARD_S)
        return true
      case Action.REWIND:
        if (live) step(-1)
        else seekBy(-BACK_S)
        return true
      case Action.FAST_FORWARD:
        if (live) step(1)
        else seekBy(FORWARD_S)
        return true
      case Action.SELECT:
        // Held on a channel, OK records it.
        if (isChannel) {
          if (!event.repeat) okKey.current.down(event.key || event.keyCode, { tap: toggleBanner, hold: () => setRecording(true) })
        } else if (!event.repeat) {
          if (live) toggleBanner()
          else togglePause()
        }
        return true
      case Action.PLAY_PAUSE:
        togglePause()
        return true
      case Action.PLAY:
        if (video.current.paused) togglePause()
        return true
      case Action.PAUSE:
        video.current.pause()
        return true
      case Action.INFO:
        toggleBanner()
        return true
      default:
        return true
    }
  })

  // --- a finger on the picture ---

  const touch = useRef(null)
  const onDown = (event) => {
    touch.current = event.target.closest('button, a, .dialog-shade') ? null : { x: event.clientX, y: event.clientY }
  }
  const onUp = (event) => {
    const from = touch.current
    touch.current = null
    if (!from || !full) return
    const dx = event.clientX - from.x
    const dy = event.clientY - from.y
    if (Math.abs(dy) > SWIPE_PX && Math.abs(dy) > 2 * Math.abs(dx) && (isChannel || (live && queue.length > 1))) {
      step(dy < 0 ? 1 : -1)
      return
    }
    if (Math.hypot(dx, dy) < 12) toggleBanner()
  }
  const onClick = (event) => {
    if (!full) deck.show()
    else if (event.target.closest('button')) show()
  }

  // --- drawing it ---

  const cls = !cur ? 'idle' : full ? 'full' : 'mini'
  const status = cur && !failed && !blocked && (state.phase === Phase.OPENING || state.phase === Phase.RETRYING || (playing && waiting))
  const statusText = state.phase === Phase.RETRYING
    ? `Reconnecting… (try ${state.attempt} of 3)`
    : playing ? 'Buffering…' : live ? 'Tuning…' : 'Opening…'
  const head = html`<video ref=${video} playsinline webkit-playsinline preload="auto" x-webkit-airplay="allow"></video>`

  if (!full || !profile) {
    return html`<div class=${`deck ${cls}`} ref=${root} onClick=${onClick} aria-hidden=${cur ? undefined : 'true'}>
      ${head}
      ${status && html`<div class="player-status"><${Spinner}>${statusText}<//></div>`}
      ${cur && blocked && !failed && html`<div class="player-status"><span class="mini-mark">▶</span></div>`}
      ${cur && failed && html`<div class="player-status"><span class="mini-mark">!</span></div>`}
    </div>`
  }

  const onAir = onNow(epg, now)
  const coming = onAir ? epg.find((p) => p.start >= onAir.end) : epg.find((p) => p.start > now)
  const favourite = isChannel && session.favourites.has(channel.id)
  const problem = failed ? playbackProblem(state.error, live) : null
  const quiet = { tabindex: '-1' }
  const stepping = isChannel || (live && queue.length > 1)
  const place = isChannel && channels.length > 1 ? channels.findIndex((c) => c.id === channel.id) : -1
  const withBanner = !!banner || pinned

  return html`<div class=${`deck full ${withBanner ? 'with-banner' : ''}`} ref=${root} data-focus-scope=${active ? '' : undefined}
    onPointerDown=${onDown} onPointerUp=${onUp} onClick=${onClick}>
    ${head}

    <div class="player-top">
      <button type="button" class="round" ...${quiet} onClick=${nav.back} aria-label="Back">‹</button>
      <span class="grow"></span>
      ${targets && html`<button type="button" class="round" ...${quiet} onClick=${sendElsewhere} aria-label="Play on another screen">⎚</button>`}
      ${canFill && html`<button type="button" class="round" ...${quiet} onClick=${fullscreen} aria-label="Full screen">⛶</button>`}
    </div>

    ${!failed && !blocked && panel !== 'ended' && html`<div class="player-middle">
      ${stepping && html`<button type="button" class="round" ...${quiet} onClick=${() => step(-1)} aria-label="Previous channel">⏮</button>`}
      ${!live && html`<button type="button" class="round" ...${quiet} onClick=${() => seekBy(-BACK_S)} aria-label="Back ten seconds">−10</button>`}
      <button type="button" class="round big" ...${quiet} onClick=${togglePause} aria-label=${paused ? 'Play' : 'Pause'}>${paused ? '▶' : '❚❚'}</button>
      ${!live && html`<button type="button" class="round" ...${quiet} onClick=${() => seekBy(FORWARD_S)} aria-label="Forward thirty seconds">+30</button>`}
      ${stepping && html`<button type="button" class="round" ...${quiet} onClick=${() => step(1)} aria-label="Next channel">⏭</button>`}
    </div>`}

    ${status && html`<div class="player-status"><${Spinner}>${statusText}<//></div>`}

    ${blocked && !failed && html`<div class="player-status solid">
      <${Button} kind="primary" first onPress=${unblock}>▶ Play<//>
    </div>`}

    ${failed && html`<div class="player-status solid">
      <${Notice} title=${problem.title} body=${problem.body} tone="bad">
        <${Button} kind="primary" first onPress=${retry}>Try again<//>
        <${Button} onPress=${nav.back}>Back<//>
      <//>
    </div>`}

    ${panel === 'ended' && html`<div class="player-status solid" ref=${panelBox}>
      <div class="notice">
        <h2>${title}</h2>
        <p>That was the end of it.</p>
        <div class="row">
          <${Button} kind="primary" first onPress=${() => episode(around_.next)}>Next: ${around_.next.name}<//>
          <${Button} onPress=${again}>Watch again<//>
          <${Button} onPress=${() => deck.stop()}>Back<//>
        </div>
      </div>
    </div>`}

    <div class="banner" aria-hidden=${withBanner ? 'false' : 'true'}>
      <div class="banner-main">
        ${isChannel && html`<span class="banner-number">${channel.number || ''}</span>
          <${Picture} cls="logo" src=${channel.logo} fallback=${initials(channel.name)} />`}
        <div class="banner-text">
          <h1>${title}${favourite ? html` <span class="star on">★</span>` : ''}</h1>
          ${isChannel
            ? html`<p class="banner-now">${onAir
                ? html`<strong>${onAir.title}</strong>`
                : html`<span class="muted">No guide for this channel</span>`}</p>`
            : beneath && html`<p class="muted">${beneath}</p>`}
        </div>
        <span class="banner-side">
          <span class="clock">${clock(now)}</span>
          ${place >= 0 && html`<span class="muted small">${place + 1} of ${channels.length}</span>`}
        </span>
      </div>

      ${isChannel && onAir && html`<${Bar} value=${progress(onAir, now)} />
        <p class="banner-times muted small"><span>${clock(onAir.start)}–${clock(onAir.end)}</span><span>${remaining(now - onAir.start, onAir.end - onAir.start)}</span></p>`}
      ${isChannel && coming && html`<p class="muted small">Next ${clock(coming.start)} <strong>${coming.title}</strong></p>`}

      ${!live && html`<div class="seek">
        <span>${span(time.position)}</span>
        <button type="button" class="seek-bar" ...${quiet} aria-label="Seek" onClick=${(e) => {
          const box = e.currentTarget.getBoundingClientRect()
          if (time.length > 0) seekTo((time.length / 1000) * ((e.clientX - box.left) / box.width))
        }}><${Bar} value=${time.length > 0 ? time.position / time.length : 0} /></button>
        <span>${time.length > 0 ? span(time.length) : '–:––'}</span>
      </div>`}
      ${!live && resumed > 0 && time.position < resumed + 20_000 && html`<p class="muted small">Picked up where it was left, at ${span(resumed)}. <button type="button" class="link" ...${quiet} onClick=${() => seekTo(0)}>Start again</button></p>`}

      ${(around_.previous || around_.next) && panel !== 'ended' && html`<div class="banner-buttons episodes" ref=${panel === 'episodes' ? panelBox : undefined}>
        ${around_.previous && html`<button type="button" class="button pill" data-focus=${panel === 'episodes' ? '' : undefined} tabindex=${panel === 'episodes' ? undefined : '-1'}
          onClick=${() => episode(around_.previous)}>⏮ ${around_.previous.name}</button>`}
        ${around_.next && html`<button type="button" class="button pill" data-focus=${panel === 'episodes' ? 'first' : undefined} tabindex=${panel === 'episodes' ? undefined : '-1'}
          onClick=${() => episode(around_.next)}>${around_.next.name} ⏭</button>`}
      </div>`}

      ${isChannel && html`<div class="banner-buttons pills">
        <button type="button" class="button pill" ...${quiet} onClick=${() => session.toggleFavourite(channel.id)}>${favourite ? '★ Favourite' : '☆ Favourite'}</button>
        ${info.saves && html`<button type="button" class="button pill" ...${quiet} onClick=${() => setRecording(true)}>● Record</button>`}
        <button type="button" class="button pill" ...${quiet} onClick=${lastChannel}>⟲ Last</button>
        <button type="button" class="button pill" ...${quiet} onClick=${toGuide}>Guide</button>
        <button type="button" class="button pill" ...${quiet} onClick=${() => deck.stop()}>■ Stop</button>
      </div>`}

      <p class="keys-hint">${isChannel
        ? `▲▼ channel · OK info${info.saves ? ' · hold OK record' : ''} · ≡ categories · 0–9 channel number · L last channel · G guide`
        : live ? '▲▼ station · BACK close'
        : `◀ −10 s · ▶ +30 s · OK pause · 0–9 jump${around_.previous || around_.next ? ' · ▼ episodes' : ''} · BACK close`}</p>
    </div>
    <${NumberOverlay} digits=${digits} />
    ${recording && isChannel && html`<${RecordDialog} channel=${channel} onAir=${onAir} onClose=${() => setRecording(false)} />`}
  </div>`
}
