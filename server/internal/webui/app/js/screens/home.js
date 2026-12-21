// A portal, open: the bar of sections down the side, and the section showing.

import { html, useCallback, useEffect, useMemo, useRef, useState } from '../view.js'
import { useApp, useLoad, useActions, Session, Button, Problem, Spinner } from '../ui.js'
import { Action } from '../keys.js'
import { focus, first, next } from '../spatial.js'
import { Live } from './live.js'
import { Guide } from './guide.js'
import { Library } from './library.js'
import { Search } from './search.js'
import { Settings } from './settings.js'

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

/**
 * What the screens of an open portal share, as `useSession()` gives it:
 *
 *  - `profile`, `account` (what the portal says of the subscription),
 *    `cleartext` (whether it is reached over plain http)
 *  - `live`: `{ data: { genres, channels, favourites }, error, busy, reload }`
 *  - `favourites`: a Set of channel ids; `toggleFavourite(id)`
 *  - `recent`: channel ids, latest first; `watched(id)`
 *  - `tab`, `show(tab, props)`: the section showing, and going to another
 *  - `playChannel(channel, list)`: puts a channel on, with the list Up and
 *    Down step through
 */
export function Home({ profile: opened, active }) {
  const { api, nav, prefs, sessions } = useApp()
  const [profile, setProfile] = useState(opened)
  const login = useLoad((signal) => api.open(profile.id, signal), [profile])
  const [tab, setTab] = useState('live')
  const [seen, setSeen] = useState(['live'])
  const [hand, setHand] = useState({})
  const rail = useRef(null)

  const ready = !!login.data
  const live = useLoad((signal) => (ready ? api.live(profile.id, false, signal) : Promise.resolve(undefined)), [profile, ready])
  const [refreshing, setRefreshing] = useState(false)
  const [favourites, setFavourites] = useState(new Set())
  const [recent, setRecent] = useState(() => prefs.recent(profile.id))
  useEffect(() => {
    if (live.data) setFavourites(new Set(live.data.favourites))
  }, [live.data])

  // Tell the server this portal is still wanted, so it keeps the login.
  useEffect(() => {
    if (!ready) return undefined
    const timer = setInterval(() => {
      if (!document.hidden) api.ping(profile.id).catch(() => {})
    }, 60_000)
    return () => clearInterval(timer)
  }, [ready, profile])

  const show = useCallback((id, props = {}) => {
    setHand((h) => ({ ...h, [id]: props }))
    setSeen((s) => (s.includes(id) ? s : [...s, id]))
    setTab(id)
  }, [])

  const favouritesRef = useRef(favourites)
  favouritesRef.current = favourites
  const toggleFavourite = useCallback(async (id) => {
    const before = favouritesRef.current
    const next = new Set(before)
    const added = !next.has(id)
    if (added) next.add(id)
    else next.delete(id)
    setFavourites(next)
    try {
      await api.setFavourites(profile.id, [...next])
      nav.toast(added ? 'Added to favourites' : 'Removed from favourites')
    } catch {
      setFavourites(before)
      nav.toast('The portal would not save that')
    }
  }, [profile])

  const watched = useCallback((id) => setRecent(prefs.watched(profile.id, id)), [profile])
  const playChannel = useCallback((channel, list) => {
    nav.push('player', { play: { channel }, channels: list })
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

  const session = useMemo(() => ({
    profile, account: login.data ? login.data.account : [], cleartext: !!(login.data && login.data.cleartext),
    live: { ...live, busy: live.busy || refreshing, reload: reloadLive },
    favourites, toggleFavourite, recent, watched, tab, show, playChannel,
    edited: setProfile,
  }), [profile, login.data, live.data, live.error, live.busy, refreshing, favourites, recent, tab])
  // Screens opened on top of this one are not inside it, and share it too.
  useEffect(() => {
    sessions.publish(session)
  }, [session])
  useEffect(() => () => sessions.publish(null), [])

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
  const sideways = () => !matchMedia('(max-width: 760px)').matches
  useActions(active, ({ action }) => {
    if (!rail.current || !stage.current) return false
    const here = document.activeElement
    const inRail = rail.current.contains(here)
    const currentTab = () => rail.current.querySelector('[aria-current="true"]')
    if (action === Action.BACK) {
      if (!inRail) focus(currentTab())
      return true
    }
    if (![Action.UP, Action.DOWN, Action.LEFT, Action.RIGHT].includes(action) || !sideways()) return false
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
  if (!ready) {
    return html`<div class="panel"><${Spinner}>Connecting to ${profile.name || hostOf(profile.portalUrl)}…<//></div>`
  }

  return html`<${Session.Provider} value=${session}>
    <div class="shell">
      <nav class="rail" ref=${rail} aria-label="Sections" data-focus-group>
        <img class="rail-mark" src="/icons/icon-192.png" alt="Cobalt TV" />
        ${TABS.map((t) => html`<${Button} key=${t.id} kind="tab" current=${tab === t.id} onPress=${() => show(t.id)}>
          <span class="tab-icon" aria-hidden="true">${t.icon}</span><span class="tab-title">${t.title}</span>
        <//>`)}
      </nav>
      <main class="stage" ref=${stage} onFocusIn=${remember}>
        ${TABS.filter((t) => seen.includes(t.id)).map((t) => html`<section key=${t.id} class=${`tab-panel tab-${t.id}`} hidden=${tab !== t.id}>
          <${t.view} active=${active && tab === t.id} ...${hand[t.id] || {}} />
        </section>`)}
      </main>
    </div>
  <//>`
}
