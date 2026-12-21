// Live TV: the groups of channels down one side, the channels of the group
// chosen down the other, each with what is on it now.

import { html, useCallback, useEffect, useMemo, useRef, useState } from '../view.js'
import { useApp, useSession, useLoad, useNow, useActions, useStretch, useLanding, Sentinel, Button, Problem, Spinner, Picture, Bar } from '../ui.js'
import { Action } from '../keys.js'
import { ChannelNumberEntry } from '../number.js'
import { clock, onNow, progress } from '../timetext.js'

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
 * where it will not, `want(channelId)` asks about the one channel in hand.
 */
export function useProgrammes(profileId) {
  const { api } = useApp()
  const grid = useLoad((signal) => api.epgGrid(profileId, 4, signal).catch(() => ({})), [profileId])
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

export function Live({ active }) {
  const { nav } = useApp()
  const session = useSession()
  const { profile, live, favourites, recent } = session
  const [group, setGroup] = useState('all')
  const now = useNow()
  const { nowOn, want } = useProgrammes(profile.id)

  const channels = (live.data && live.data.channels) || []
  const genres = (live.data && live.data.genres) || []
  const groups = useMemo(() => [
    { id: 'all', title: 'All channels' },
    { id: 'fav', title: 'Favourites' },
    { id: 'recent', title: 'Recent' },
    ...genres.filter((g) => g.id !== '*').map((g) => ({ id: `g:${g.id}`, title: g.title })),
  ], [genres])

  const shownList = useMemo(() => {
    if (group === 'all') return channels
    if (group === 'fav') return channels.filter((c) => favourites.has(c.id))
    if (group === 'recent') {
      const byId = new Map(channels.map((c) => [c.id, c]))
      return recent.map((id) => byId.get(id)).filter(Boolean)
    }
    return channels.filter((c) => `g:${c.genreId}` === group)
  }, [group, channels, favourites, recent])

  const [shown, more, reach] = useStretch(shownList.length, group)

  const play = (channel) => session.playChannel(channel, shownList.includes(channel) ? shownList : channels)
  const [digits, pushDigit] = useNumberEntry((n) => {
    const channel = channels.find((c) => c.number === n)
    if (channel) play(channel)
    else nav.toast(`No channel ${n}`)
  })

  const focused = () => {
    const id = document.activeElement && document.activeElement.dataset.channel
    return id ? channels.find((c) => c.id === id) : undefined
  }
  useActions(active, ({ action, digit }) => {
    switch (action) {
      case Action.DIGIT:
        pushDigit(digit)
        return true
      case Action.MENU: {
        const channel = focused()
        if (channel) session.toggleFavourite(channel.id)
        return !!channel
      }
      case Action.LAST_CHANNEL: {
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

  if (!live.data) {
    return live.error
      ? html`<div class="pad"><${Problem} error=${live.error} onRetry=${live.reload} /></div>`
      : html`<div class="pad"><${Spinner}>Fetching channels…<//></div>`
  }

  const title = groups.find((g) => g.id === group).title
  const empty = {
    fav: 'No favourites yet. Press MENU (or M) on a channel, or tap its star.',
    recent: 'Nothing watched here yet.',
  }[group] || 'No channels here.'

  return html`<div class="split">
    <aside class="groups" aria-label="Groups" data-focus-group>
      ${groups.map((g) => html`<${Button} key=${g.id} kind="group" current=${g.id === group} onPress=${() => setGroup(g.id)}>${g.title}<//>`)}
    </aside>
    <div class="column framed">
      <header class="bar-top">
        <h1>${title}</h1>
        <span class="muted">${shownList.length} ${shownList.length === 1 ? 'channel' : 'channels'}</span>
        <span class="grow"></span>
        <span class="clock">${clock(now)}</span>
      </header>
      ${shownList.length === 0 && html`<p class="empty">${empty}</p>`}
      <div class="scroll">
      <ul class="channels" ref=${list} onFocusIn=${onFocusIn}>
        ${shownList.slice(0, shown).map((c, index) => {
          const on = onNow(nowOn(c.id), now)
          const fav = favourites.has(c.id)
          return html`<li class="channel" key=${c.id}>
            <button type="button" class="button channel-main" data-focus=${index === 0 ? 'first' : ''} data-channel=${c.id} data-index=${index} onClick=${() => play(c)}>
              <span class="channel-number">${c.number || ''}</span>
              <${Picture} cls="logo" src=${c.logo} fallback=${initials(c.name)} />
              <span class="channel-text">
                <strong>${c.name}</strong>
                ${on
                  ? html`<span class="muted now-line">${on.title}<span class="times"> · ${clock(on.start)}–${clock(on.end)}</span></span><${Bar} value=${progress(on, now)} />`
                  : html`<span class="faint now-line">\u00a0</span>`}
              </span>
            </button>
            <button type="button" class=${`star ${fav ? 'on' : ''}`} tabindex="-1" aria-pressed=${fav ? 'true' : 'false'}
              aria-label=${fav ? `Remove ${c.name} from favourites` : `Add ${c.name} to favourites`}
              onClick=${() => session.toggleFavourite(c.id)}>${fav ? '★' : '☆'}</button>
          </li>`
        })}
      </ul>
      ${shown < shownList.length && html`<${Sentinel} onSeen=${more} />`}
      </div>
      <footer class="keys-hint">OK play · MENU favourite · 0–9 channel number · G guide</footer>
    </div>
    <${NumberOverlay} digits=${digits} />
  </div>`
}
