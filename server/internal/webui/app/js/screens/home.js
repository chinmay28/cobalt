// A portal, open: the bar of sections (down the side on a television, along
// the bottom on a phone), the section showing, and on a phone the channel
// that is playing as a strip above the bar.

import { html, useCallback, useEffect, useMemo, useRef, useState } from '../view.js'
import { useApp, useSession, useLoad, useActions, useDeck, useNarrow, useNow, Session, Button, Problem, Spinner, Bar } from '../ui.js'
import { Action } from '../keys.js'
import { focus, first, next } from '../spatial.js'
import { staysOn } from '../deck.js'
import { isActive } from '../sizes.js'
import { clock, onNow, progress } from '../timetext.js'
import { Live, useOnNow } from './live.js'
import { Guide } from './guide.js'
import { Library } from './library.js'
import { Search } from './search.js'
import { Settings } from './settings.js'
import { useTransfers } from './downloads.js'

const TABS = [
  { id: 'live', title: 'Live TV', icon: '◉', view: Live },
  { id: 'guide', title: 'Guide', icon: '▤', view: Guide },
  { id: 'library', title: 'Library', icon: '▦', view: Library },
  { id: 'search', title: 'Search', icon: '⌕', view: Search },
  { id: 'settings', title: 'Settings', icon: '⚙', view: Settings },
]

const hostOf = (url) => {
  try {
    return new URL(url).host
  } catch {
    return url
  }
}

/** Opens the portal, then shows it. `resumed` says it was opened without being asked for: the one that was open last. */
export function Home({ profile: opened, resumed = false, active }) {
  const { api, nav, kept } = useApp()
  const [profile, setProfile] = useState(opened)
  // The section that was showing, for a portal that is opened again after
  // being edited: back where the edit was made from, not at the start.
  const where = useRef('live')
  const login = useLoad(async (signal) => {
    const got = await api.open(profile.id, signal)
    // What is remembered for the portal is the server's from here on.
    kept.attach(profile.id, got.keeps ? got.kept : null)
    return got
  }, [profile])

  const others = html`<${Button} onPress=${() => nav.reset('profiles')}>Other portals<//>`
  if (login.error && !login.data) {
    const edit = () => nav.push('editor', {
      profile,
      onDone: (saved) => saved && setProfile(saved),
      onRemoved: () => nav.reset('profiles'),
    })
    return html`<div class="panel">
      <${Problem} error=${login.error} host=${hostOf(profile.portalUrl)} onRetry=${login.reload}>
        <${Button} onPress=${edit}>Edit this portal<//>
        ${others}
      <//>
      <p class="muted small">${profile.name} · ${hostOf(profile.portalUrl)} · ${profile.mac}</p>
    </div>`
  }
  if (!login.data) {
    return html`<div class="panel"><${Spinner}>Connecting to ${profile.name || hostOf(profile.portalUrl)}…<//></div>`
  }
  return html`<${Portal} key=${profile.id} profile=${profile} login=${login.data} resumed=${resumed} active=${active} edited=${setProfile} where=${where} />`
}

/**
 * What the screens of an open portal share, as `useSession()` gives it:
 *
 *  - `profile`, `account` (what the portal says of the subscription),
 *    `cleartext` (whether it is reached over plain http)
 *  - `live`: `{ data: { genres, channels, favourites }, error, busy, reload }`
 *  - `favourites`: a Set of channel ids; `toggleFavourite(id)`
 *  - `recent`: channel ids, latest first; `watched(id)`
 *  - `group`, `setGroup(id)`: the list of channels live TV shows, which the
 *    portal is opened on again next time
 *  - `tab`, `show(tab, props)`: the section showing, and going to another
 *  - `playChannel(channel, list)`: puts a channel on, with the list Up and
 *    Down step through; one that is on already is only made full screen
 *  - `saving`: how many downloads and recordings are under way or waiting
 */
function Portal({ profile, login, resumed, active, edited, where }) {
  const { api, nav, prefs, sessions, info } = useApp()
  const deck = useDeck()
  const narrow = useNarrow()
  const [tab, setTab] = useState(where.current)
  const [seen, setSeen] = useState([where.current])
  where.current = tab
  const [hand, setHand] = useState({})
  const rail = useRef(null)

  const live = useLoad((signal) => api.live(profile.id, false, signal), [profile])
  const [refreshing, setRefreshing] = useState(false)
  const [favourites, setFavourites] = useState(new Set())
  const [recent, setRecent] = useState(() => prefs.recent(profile.id))
  const [group, setGroupState] = useState(() => prefs.lastList(profile.id) || 'all')
  useEffect(() => {
    if (live.data) setFavourites(new Set(live.data.favourites))
  }, [live.data])

  // Tell the server this portal is still wanted, so it keeps the login.
  useEffect(() => {
    const timer = setInterval(() => {
      if (!document.hidden) api.ping(profile.id).catch(() => {})
    }, 60_000)
    return () => clearInterval(timer)
  }, [profile])

  const show = useCallback((id, props = {}) => {
    setHand((h) => ({ ...h, [id]: props }))
    setSeen((s) => (s.includes(id) ? s : [...s, id]))
    setTab(id)
  }, [])
  const setGroup = useCallback((id) => {
    setGroupState(id)
    prefs.setLastList(profile.id, id)
  }, [profile])

  const favouritesRef = useRef(favourites)
  favouritesRef.current = favourites
  const toggleFavourite = useCallback(async (id) => {
    const before = favouritesRef.current
    const after = new Set(before)
    const added = !after.has(id)
    if (added) after.add(id)
    else after.delete(id)
    setFavourites(after)
    try {
      await api.setFavourites(profile.id, [...after])
      nav.toast(added ? 'Added to favourites' : 'Removed from favourites')
    } catch {
      setFavourites(before)
      nav.toast('The portal would not save that')
    }
  }, [profile])

  const watched = useCallback((id) => setRecent(prefs.watched(profile.id, id)), [profile])
  const playChannel = useCallback((channel, list) => {
    if (deck.isOn({ channel })) deck.show()
    else deck.play({ play: { channel }, channels: list })
  }, [])

  const reloadLive = useCallback(async () => {
    setRefreshing(true)
    try {
      await api.live(profile.id, true)
    } catch {
      // The reload below says what went wrong.
    }
    setRefreshing(false)
    live.reload()
  }, [profile, live.reload])

  // What is being saved, for the count beside Downloads.
  const transfers = useTransfers(!!info.saves, 8000)
  const saving = (transfers.jobs || []).filter(isActive).length

  const session = useMemo(() => ({
    profile, account: login.account || [], cleartext: !!login.cleartext, shared: !!login.keeps,
    live: { ...live, busy: live.busy || refreshing, reload: reloadLive },
    favourites, toggleFavourite, recent, watched, group, setGroup, tab, show, playChannel, saving,
    edited,
  }), [profile, login, live.data, live.error, live.busy, refreshing, favourites, recent, group, tab, saving])
  // Screens opened on top of this one are not inside it, and share it too.
  useEffect(() => {
    sessions.publish(session)
  }, [session])
  useEffect(() => () => sessions.publish(null), [])

  // Opened by itself, as the portal that was open last, a television goes
  // straight back to the channel that was on, beside the list. A phone is
  // shown it, one tap away: it may be on a train.
  const channels = (live.data && live.data.channels) || []
  const lastChannel = channels.find((c) => c.id === recent[0])
  const began = useRef(false)
  useEffect(() => {
    if (began.current || !live.data) return
    began.current = true
    if (resumed && lastChannel && !narrow && !deck.current) deck.play({ play: { channel: lastChannel }, channels }, { full: false })
  }, [live.data])

  // The bar and the section showing are two places, and the arrows do not
  // wander from one to the other by accident: Left from the section's edge
  // goes to the bar, at the section showing; Right from the bar goes back to
  // where the focus was. Back, from anywhere in a section, goes to the bar;
  // from the bar there is nowhere further back to go.
  const stage = useRef(null)
  const lastIn = useRef({})
  const remember = (event) => {
    lastIn.current[tab] = event.target
  }
  useActions(active, ({ action }) => {
    if (!rail.current || !stage.current) return false
    const here = document.activeElement
    const inRail = rail.current.contains(here)
    const currentTab = () => rail.current.querySelector('[aria-current="true"]')
    if (action === Action.BACK) {
      if (!inRail) focus(currentTab())
      return true
    }
    if (![Action.UP, Action.DOWN, Action.LEFT, Action.RIGHT].includes(action) || narrow) return false
    if (inRail && action === Action.RIGHT) {
      const panel = stage.current.querySelector('.tab-panel:not([hidden])')
      const was = lastIn.current[tab]
      focus(was && was.isConnected && was.getClientRects().length ? was : panel && first(panel))
      return true
    }
    // Out of the section only leftwards; out of the bar only rightwards.
    const to = next(action)
    if (to && (inRail === rail.current.contains(to) || (!inRail && action === Action.LEFT))) focus(to)
    return true
  })

  const playing = deck.current && staysOn(deck.current.play) ? deck.current.play.channel : null
  // Beside the list on a television; in the bar's own corner everywhere else.
  const railSlot = !narrow && playing && !deck.full && tab !== 'live'

  return html`<${Session.Provider} value=${session}>
    <div class="shell">
      <nav class="rail" ref=${rail} aria-label="Sections" data-focus-group>
        <img class="rail-mark" src="/icons/icon-192.png" alt="Cobalt TV" />
        ${TABS.map((t) => html`<${Button} key=${t.id} kind="tab" current=${tab === t.id} onPress=${() => show(t.id)}>
          <span class="tab-icon" aria-hidden="true">${t.icon}</span><span class="tab-title">${t.title}</span>
        <//>`)}
        ${info.saves && html`<${Button} kind="tab downloads" onPress=${() => nav.push('downloads')}>
          <span class="tab-icon" aria-hidden="true">↓</span><span class="tab-title">Downloads${saving > 0 ? ` · ${saving}` : ''}</span>
        <//>`}
        <span class="grow"></span>
        ${railSlot && html`<div class="rail-preview">
          <div class="slot" data-deck-slot></div>
          <span class="small clamp">${playing.number ? `${playing.number} ` : ''}${playing.name}</span>
          <${Button} kind="quiet" onPress=${() => deck.stop()}>■ Stop<//>
        </div>`}
      </nav>
      <main class="stage" ref=${stage} onFocusIn=${remember}>
        ${TABS.filter((t) => seen.includes(t.id)).map((t) => html`<section key=${t.id} class=${`tab-panel tab-${t.id}`} hidden=${tab !== t.id}>
          <${t.view} active=${active && tab === t.id} ...${hand[t.id] || {}} />
        </section>`)}
      </main>
      ${narrow && (playing || lastChannel) && html`<${Strip} channel=${playing || lastChannel} on=${!!playing} />`}
    </div>
  <//>`
}

/**
 * A phone's mini-player: the channel that is playing (or, with nothing on,
 * the one that was on last) above the bar, to tap for full screen or to stop.
 */
function Strip({ channel, on }) {
  const { deck } = useApp()
  const session = useSession()
  const now = useNow()
  const programme = onNow(useOnNow(session.profile.id, channel.id), now)
  const open = () => session.playChannel(channel, (session.live.data && session.live.data.channels) || [])
  return html`<div class="strip-player">
    <button type="button" class="strip-main" onClick=${open} aria-label=${on ? `${channel.name}, full screen` : `Watch ${channel.name}`}>
      <span class=${`slot ${on ? '' : 'off'}`} data-deck-slot=${on ? '' : undefined}>${on ? '' : '▶'}</span>
      <span class="strip-text">
        <strong>${channel.number ? `${channel.number}  ` : ''}${channel.name}</strong>
        <span class="muted small now-line">${programme ? programme.title : on ? '\u00a0' : 'Watched last'}</span>
        ${programme && html`<${Bar} value=${progress(programme, now)} />`}
      </span>
    </button>
    ${on && html`<button type="button" class="round" onClick=${() => deck.stop()} aria-label="Stop">■</button>`}
    ${!on && programme && html`<span class="muted small times">${clock(programme.end)}</span>`}
  </div>`
}
