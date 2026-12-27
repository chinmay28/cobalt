// Live TV: the categories down one side, the channels of the one chosen
// beside them, each with what is on it now, and on a television the channel
// that is playing beside those. On a phone: a wall of tiles, one to a
// category, and the channels of the one tapped as tiles or as a list.

import { html, useCallback, useEffect, useMemo, useRef, useState } from '../view.js'
import { useApp, useSession, useLoad, useNow, useActions, useStretch, useLanding, useDeck, useNarrow, usePrefs, useFrames, held, Sentinel, Button, Problem, Spinner, Picture, Bar } from '../ui.js'
import { Action } from '../keys.js'
import { ChannelNumberEntry } from '../number.js'
import { clock, onNow, progress, remaining } from '../timetext.js'
import { arrange } from '../categories.js'
import { staysOn } from '../deck.js'
import { MAX_CHANNELS } from '../guidegrid.js'
import { Level, startsOn, tiled } from '../tiles.js'
import { covers } from '../frames.js'
import { useCategoryEntries, LIVE_FIXED, CategoryWall } from './categories.js'

/** How long after the last number key a channel number counts as finished. */
const NUMBER_PAUSE_MS = 1500

/**
 * Number keys gathered into a channel number: `[digits, push]`. `digits` is
 * what has been typed so far, to show; `push(digit)` takes a key.
 * `onNumber(n)` is told the number once it is complete.
 */
export function useNumberEntry(onNumber) {
  const entry = useRef(null)
  if (!entry.current) entry.current = new ChannelNumberEntry()
  const latest = useRef(onNumber)
  latest.current = onNumber
  const timer = useRef(null)
  const [digits, setDigits] = useState('')
  const finish = useCallback(() => {
    clearTimeout(timer.current)
    const n = entry.current.take()
    setDigits('')
    if (n !== null) latest.current(n)
  }, [])
  const push = useCallback((digit) => {
    clearTimeout(timer.current)
    const complete = entry.current.push(digit)
    setDigits(entry.current.digits)
    if (complete) finish()
    else if (!entry.current.isEmpty) timer.current = setTimeout(finish, NUMBER_PAUSE_MS)
  }, [finish])
  useEffect(() => () => clearTimeout(timer.current), [])
  return [digits, push]
}

/** The channel number being typed, large, in a corner. */
export function NumberOverlay({ digits }) {
  return digits ? html`<div class="number-entry" role="status">${digits}<span class="caret">_</span></div>` : null
}

const initials = (name) => name.split(/\s+/).filter(Boolean).slice(0, 2).map((w) => w[0]).join('').toUpperCase()

/**
 * What is on each channel: `nowOn(channelId)` gives the programmes known for
 * it. One question to the portal answers for every channel where it will;
 * where it will not, or there are more than `MAX_CHANNELS` channels to
 * answer for, `want(channelId)` asks about the one channel in hand.
 */
export function useProgrammes(profileId) {
  const { api } = useApp()
  const { live } = useSession()
  const many = ((live.data && live.data.channels) || []).length > MAX_CHANNELS
  const grid = useLoad((signal) => (many ? Promise.resolve({}) : api.epgGrid(profileId, 4, signal).catch(() => ({}))), [profileId, many])
  useEffect(() => {
    const timer = setInterval(grid.reload, 15 * 60_000)
    return () => clearInterval(timer)
  }, [grid.reload])
  const [single, setSingle] = useState({})
  const asked = useRef(new Set())
  const timer = useRef(null)
  const whole = grid.data && Object.keys(grid.data).length > 0
  const want = useCallback((channelId) => {
    clearTimeout(timer.current)
    if (whole || grid.busy || asked.current.has(channelId)) return
    // Not on every step of a held-down arrow: only where the focus rests.
    timer.current = setTimeout(async () => {
      asked.current.add(channelId)
      try {
        const list = await api.epgNow(profileId, channelId)
        setSingle((s) => ({ ...s, [channelId]: list }))
      } catch {
        // No guide for this one; the row simply says nothing.
      }
    }, 400)
  }, [whole, grid.busy, profileId])
  useEffect(() => () => clearTimeout(timer.current), [])
  const nowOn = useCallback((channelId) => (whole && grid.data[channelId]) || single[channelId] || [], [whole, grid.data, single])
  return { nowOn, want }
}

/** What is on one channel, now and next, asked again every five minutes: a list of programmes. */
export function useOnNow(profileId, channelId) {
  const { api } = useApp()
  const [list, setList] = useState([])
  useEffect(() => {
    setList([])
    if (!channelId) return undefined
    let wanted = true
    const ask = () => api.epgNow(profileId, channelId).then((got) => wanted && setList(got), () => {})
    ask()
    const timer = setInterval(ask, 5 * 60_000)
    return () => {
      wanted = false
      clearInterval(timer)
    }
  }, [profileId, channelId])
  return list
}

/** The ids of the categories a channel is in, as the wall of them has them. */
export function listsOf(channel, favourites, hidden = []) {
  if (!channel) return []
  const genre = `g:${channel.genreId}`
  return [...(hidden.includes(genre) ? [] : ['all']), ...(favourites.has(channel.id) ? ['fav'] : []), 'recent', genre]
}

/** The channels of a group: `all` leaves out those of hidden categories. */
export function channelsOf(group, channels, favourites, recent, hidden = []) {
  if (group === 'all') return hidden.length ? channels.filter((c) => !hidden.includes(`g:${c.genreId}`)) : channels
  if (group === 'fav') return channels.filter((c) => favourites.has(c.id))
  if (group === 'recent') {
    const byId = new Map(channels.map((c) => [c.id, c]))
    return recent.map((id) => byId.get(id)).filter(Boolean)
  }
  return channels.filter((c) => `g:${c.genreId}` === group)
}

export function Live({ active }) {
  const { nav } = useApp()
  const session = useSession()
  const { profile, live, favourites, recent } = session
  const deck = useDeck()
  const narrow = useNarrow()
  const prefs = usePrefs()
  const now = useNow()
  const { nowOn, want } = useProgrammes(profile.id)

  const channels = (live.data && live.data.channels) || []
  const { entries } = useCategoryEntries('itv')
  const kept = prefs.categories(profile.id, 'itv')
  const shelf = useMemo(() => arrange(entries, kept, LIVE_FIXED), [entries, kept.pinned.join(), kept.hidden.join()])
  // A list that has been hidden, or that the portal no longer has, is not shown: All is.
  const group = shelf.shown.some((e) => e.id === session.group) ? session.group : 'all'
  const shownList = useMemo(
    () => channelsOf(group, channels, favourites, recent, kept.hidden),
    [group, channels, favourites, recent, kept.hidden.join()],
  )
  const [shown, more, reach] = useStretch(shownList.length, group)
  // A phone: the wall of categories, or the channels of the one chosen from it.
  const [level, setLevel] = useState(() => startsOn(prefs.lastList(profile.id)))
  const tiles = tiled(prefs.view('channels'), narrow)
  // The still of the channel watched last in each category, for its tile.
  const frames = useFrames()
  const stills = frames.ids(profile.id).join('\n')
  const pictures = useMemo(() => {
    const byId = new Map(channels.map((c) => [c.id, c]))
    const found = covers(recent, (id) => !!frames.get(profile.id, id), (id) => listsOf(byId.get(id), favourites, kept.hidden))
    return new Map([...found].map(([list, id]) => [list, frames.get(profile.id, id)]))
  }, [stills, channels, recent, favourites, kept.hidden.join()])

  const play = (channel) => session.playChannel(channel, shownList.includes(channel) ? shownList : channels)
  const [digits, pushDigit] = useNumberEntry((n) => {
    const channel = channels.find((c) => c.number === n)
    if (channel) play(channel)
    else nav.toast(`No channel ${n}`)
  })
  const open = (id) => {
    session.setGroup(id)
    setLevel(Level.LIST)
  }
  const manage = () => nav.push('categories', { scope: 'itv', onChoose: open })
  const pin = (entry) => {
    const on = !kept.isPinned(entry.id)
    prefs.setCategories(profile.id, 'itv', kept.withPinned(entry.id, on))
    nav.toast(on ? `${entry.title} pinned to the top` : `${entry.title} unpinned`)
  }

  const focused = () => {
    const id = document.activeElement && document.activeElement.dataset.channel
    return id ? channels.find((c) => c.id === id) : undefined
  }
  useActions(active, ({ action, digit }) => {
    switch (action) {
      case Action.DIGIT:
        pushDigit(digit)
        return true
      case Action.MENU:
        manage()
        return true
      case Action.LAST_CHANNEL: case Action.PLAY_PAUSE: {
        const channel = channels.find((c) => c.id === recent[0])
        if (channel) play(channel)
        return true
      }
      case Action.GUIDE: {
        const channel = focused()
        session.show('guide', channel ? { channelId: channel.id } : {})
        return true
      }
      default:
        return false
    }
  })

  const onFocusIn = (event) => {
    const el = event.target.closest('[data-channel]')
    if (!el) return
    want(el.dataset.channel)
    reach(Number(el.dataset.index))
  }

  // The channels arrive after the bar of sections has taken the focus: the
  // first time, it belongs on the first channel.
  const list = useRef(null)
  useLanding(list, !!live.data, active)

  const playing = deck.current && staysOn(deck.current.play) ? deck.current.play.channel : null

  if (!live.data) {
    return live.error
      ? html`<div class="pad"><${Problem} error=${live.error} onRetry=${live.reload} /></div>`
      : html`<div class="pad"><${Spinner}>Fetching channels…<//></div>`
  }

  const current = shelf.shown.find((e) => e.id === group)
  const empty = {
    fav: narrow
      ? 'No favourites yet. Tap the star at the end of a channel’s row.'
      : 'No favourites yet. Hold OK on a channel, or click its star.',
    recent: 'Nothing watched here yet.',
  }[group] || 'No channels here.'
  const category = (e, kind) => html`<${Button} key=${e.id} kind="group" current=${e.id === group} onPress=${() => session.setGroup(e.id)}
    onHold=${kind === 'fixed' ? undefined : () => pin(e)}>
    <span class="grow">${kind === 'pinned' ? '📌 ' : ''}${e.title}</span>
    <span class="count">${e.count}</span>
  <//>`

  const rows = html`<ul class=${`channels ${tiles ? 'tiled' : ''}`} ref=${list} onFocusIn=${onFocusIn}>
    ${shownList.slice(0, shown).map((c, index) => {
      const on = onNow(nowOn(c.id), now)
      const fav = favourites.has(c.id)
      const isOn = playing && playing.id === c.id
      return html`<li class=${`channel ${isOn ? 'on' : ''}`} key=${c.id}>
        <button type="button" class="button channel-main" data-focus=${index === 0 ? 'first' : ''} data-channel=${c.id} data-index=${index}
          onClick=${() => play(c)} ...${held(() => session.toggleFavourite(c.id))}>
          <span class="channel-number">${c.number || ''}</span>
          ${tiles && frames.get(profile.id, c.id)
            ? html`<${Picture} cls="logo shot" src=${frames.get(profile.id, c.id)} fallback=${initials(c.name)} />`
            : html`<${Picture} cls="logo" src=${c.logo} fallback=${initials(c.name)} />`}
          <span class="channel-text">
            <strong>${c.name}</strong>
            ${on
              ? html`<span class="muted now-line">${on.title}<span class="times"> · ${clock(on.start)}–${clock(on.end)}</span></span><${Bar} value=${progress(on, now)} />`
              : html`<span class="faint now-line">\u00a0</span>`}
          </span>
          ${c.catchupDays > 0 && html`<span class="faint catchup" title="Keeps programmes to watch again" aria-label="Catch-up">⟲</span>`}
          ${isOn && html`<span class="on-dot" aria-label="Playing">●</span>`}
        </button>
        <button type="button" class=${`star ${fav ? 'on' : ''}`} tabindex="-1" aria-pressed=${fav ? 'true' : 'false'}
          aria-label=${fav ? `Remove ${c.name} from favourites` : `Add ${c.name} to favourites`}
          onClick=${() => session.toggleFavourite(c.id)}>${fav ? '★' : '☆'}</button>
      </li>`
    })}
  </ul>`
  const count = html`<span class="muted">${shownList.length} ${shownList.length === 1 ? 'channel' : 'channels'}</span>`

  if (narrow) {
    return html`<div class="phone-page">
      ${level === Level.WALL
        ? html`<${CategoryWall} title="Live TV" shelf=${shelf} current=${group} pictures=${pictures} onChoose=${open} onPin=${pin} onManage=${manage} />`
        : html`<div class="column framed">
          <header class="bar-top">
            <${Button} kind="chip back" label="Back to categories" onPress=${() => setLevel(Level.WALL)}>‹ ${current.title}<//>
            ${count}
            <span class="grow"></span>
            <${Button} kind="quiet" label=${tiles ? 'Show as a list' : 'Show as tiles'}
              onPress=${() => prefs.setView('channels', tiles ? 'list' : 'tiles')}>${tiles ? '☰' : '▦'}<//>
          </header>
          ${shownList.length === 0 && html`<p class="empty">${empty}</p>`}
          <div class="scroll">
            ${rows}
            ${shown < shownList.length && html`<${Sentinel} onSeen=${more} />`}
          </div>
        </div>`}
      <${NumberOverlay} digits=${digits} />
    </div>`
  }

  return html`<div class=${`split ${playing && !deck.full ? 'with-preview' : ''}`}>
    <aside class="groups" aria-label="Categories" data-focus-group>
      ${shelf.fixed.map((e) => category(e, 'fixed'))}
      ${shelf.pinned.length > 0 && html`<span class="groups-title">Pinned</span>`}
      ${shelf.pinned.map((e) => category(e, 'pinned'))}
      ${shelf.pinned.length > 0 && shelf.rest.length > 0 && html`<span class="groups-title">More</span>`}
      ${shelf.rest.map((e) => category(e, 'rest'))}
      <${Button} kind="manage" onPress=${manage}>Pin & hide…<//>
      ${shelf.hidden.length > 0 && html`<span class="muted small hidden-count">${shelf.hidden.length} hidden</span>`}
    </aside>
    <div class="column framed">
      <header class="bar-top">
        <h1>${current.title}</h1>
        ${count}
        <span class="grow"></span>
        <span class="clock">${clock(now)}</span>
      </header>
      ${shownList.length === 0 && html`<p class="empty">${empty}</p>`}
      <div class="scroll">
      ${rows}
      ${shown < shownList.length && html`<${Sentinel} onSeen=${more} />`}
      </div>
      <footer class="keys-hint">OK watch · hold OK favourite · 0–9 channel number · ≡ categories · G guide</footer>
    </div>
    ${playing && !deck.full && html`<${Preview} channel=${playing} programmes=${nowOn(playing.id)} now=${now} />`}
    <${NumberOverlay} digits=${digits} />
  </div>`
}

/** Beside the list on a television: the channel that is playing, and what is on it. */
function Preview({ channel, programmes, now }) {
  const { deck } = useApp()
  const { profile } = useSession()
  const own = useOnNow(profile.id, channel.id)
  const list = programmes.length ? programmes : own
  const on = onNow(list, now)
  const coming = on ? list.find((p) => p.start >= on.end) : list.find((p) => p.start > now)
  return html`<aside class="preview" aria-label="Playing">
    <div class="slot" data-deck-slot></div>
    <h2 class="preview-title">${channel.number ? `${channel.number}  ` : ''}${channel.name}</h2>
    ${on
      ? html`<p class="preview-now">${on.title}</p>
        <p class="muted small">${clock(on.start)} – ${clock(on.end)} · ${remaining(now - on.start, on.end - on.start)}</p>
        <${Bar} value=${progress(on, now)} />
        ${on.description && html`<p class="muted clamp four">${on.description}</p>`}`
      : html`<p class="muted">No guide for this channel</p>`}
    ${coming && html`<p class="muted small">Next ${clock(coming.start)}</p><p>${coming.title}</p>`}
    <div class="row">
      <${Button} kind="quiet" onPress=${() => deck.stop()}>■ Stop<//>
    </div>
  </aside>`
}
