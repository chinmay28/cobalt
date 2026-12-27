// The small pieces every screen is made of.

import { html, createContext, useContext, useEffect, useRef, useState, useCallback } from './view.js'
import { problem } from './messages.js'
import { focus, first } from './spatial.js'
import { Action } from './keys.js'

/**
 * What every screen can reach: `{ api, info, prefs, book, deck, nav }`, where
 * `nav` is `{ push(name, props), back(), reset(name, props), toast(text) }`
 * and `deck` is what is playing (see deck.js).
 */
export const App = createContext(null)
export const useApp = () => useContext(App)

/**
 * What the screens of an open portal can reach besides: see home.js. Inside
 * the home screen it comes down the tree; a screen opened on top of it is
 * told through `app.sessions`, and hears of every change the same.
 */
export const Session = createContext(null)
export function useSession() {
  const inside = useContext(Session)
  const { sessions } = useApp()
  const [, again] = useState(0)
  useEffect(() => (inside ? undefined : sessions.subscribe(() => again((n) => n + 1))), [inside, sessions])
  return inside || sessions.current
}

/** The open portal's session, for the screens that are not inside its tree. */
export class Sessions {
  constructor() {
    this.current = null
    this.listeners = new Set()
  }

  publish(session) {
    this.current = session
    for (const listener of [...this.listeners]) listener()
  }

  /** Returns what stops the listening. */
  subscribe(listener) {
    this.listeners.add(listener)
    return () => this.listeners.delete(listener)
  }
}

/**
 * Has `handler(action, event)` hear the remote while `active`. It returns
 * true for what it dealt with; anything else falls to the screen below it,
 * and in the end to moving the focus. With `modal`, nothing below it hears
 * anything: what it leaves alone goes straight to moving the focus.
 */
export function useActions(active, handler, modal = false) {
  const { actions } = useApp()
  const latest = useRef(handler)
  latest.current = handler
  useEffect(() => {
    if (!active) return undefined
    const entry = (action, event) => latest.current(action, event)
    entry.modal = modal
    actions.push(entry)
    return () => {
      const at = actions.indexOf(entry)
      if (at >= 0) actions.splice(at, 1)
    }
  }, [active, actions])
}

/**
 * Runs `load(signal)` now and whenever `deps` change: `{ data, error, busy,
 * reload }`. An answer that arrives after a newer question was asked is
 * dropped.
 */
export function useLoad(load, deps) {
  const [state, setState] = useState({ data: undefined, error: null, busy: true })
  const [turn, setTurn] = useState(0)
  useEffect(() => {
    const abort = new AbortController()
    setState((s) => ({ data: s.data, error: null, busy: true }))
    load(abort.signal).then(
      (data) => abort.signal.aborted || setState({ data, error: null, busy: false }),
      (error) => abort.signal.aborted || setState({ data: undefined, error, busy: false }),
    )
    return () => abort.abort()
  }, [...deps, turn])
  const reload = useCallback(() => setTurn((t) => t + 1), [])
  return { ...state, reload }
}

/**
 * When `ready` turns true, moves the focus into the element `ref` holds,
 * unless it is in there already: a list that arrives after its screen opened
 * finds the focus waiting somewhere else, on a Back button or a bar of
 * sections, and the list is what the screen is for.
 */
export function useLanding(ref, ready, active = true) {
  useEffect(() => {
    if (!ready || !active || !ref.current || ref.current.contains(document.activeElement)) return
    focus(first(ref.current))
  }, [ready])
}

/** The time now, kept fresh every `everyMs`. */
export function useNow(everyMs = 30_000) {
  const [now, setNow] = useState(Date.now())
  useEffect(() => {
    const timer = setInterval(() => setNow(Date.now()), everyMs)
    return () => clearInterval(timer)
  }, [everyMs])
  return now
}

/**
 * Shows a long list a stretch at a time: `[shown, more, reach]`. `more()`
 * shows the next stretch; `reach(index)` shows as far as `index`. Starts over
 * when `key` changes.
 */
export function useStretch(total, key, step = 120) {
  const [state, setState] = useState({ key, shown: step })
  const shown = state.key === key ? state.shown : step
  const more = useCallback(() => setState((s) => ({ key, shown: (s.key === key ? s.shown : step) + step })), [key, step])
  const reach = useCallback(
    (index) => setState((s) => {
      const have = s.key === key ? s.shown : step
      return index + 20 < have ? s : { key, shown: index + step }
    }),
    [key, step],
  )
  return [Math.min(shown, total), more, reach]
}

/** Calls `onSeen` when it scrolls into view: the end of a list asking for more. */
export function Sentinel({ onSeen }) {
  const ref = useRef(null)
  const latest = useRef(onSeen)
  latest.current = onSeen
  useEffect(() => {
    if (!ref.current || typeof IntersectionObserver === 'undefined') return undefined
    const observer = new IntersectionObserver((entries) => {
      if (entries.some((e) => e.isIntersecting)) latest.current()
    }, { rootMargin: '600px' })
    observer.observe(ref.current)
    return () => observer.disconnect()
  }, [])
  return html`<div class="sentinel" ref=${ref}></div>`
}

/**
 * What makes an element answer to being held (see hold.js): spread it into
 * the element. Nothing for no `onHold`.
 */
export function held(onHold) {
  if (!onHold) return {}
  return {
    'data-hold': '',
    ref: (el) => {
      if (el) el.onholdpress = onHold
    },
  }
}

/** A button the remote can reach. `onHold` is what holding it does. */
export function Button({ onPress, onHold, kind = '', first = false, current = false, disabled = false, label, children, ...rest }) {
  return html`<button
    type="button"
    class=${`button ${kind}`}
    data-focus=${first ? 'first' : ''}
    aria-current=${current ? 'true' : undefined}
    aria-label=${label}
    disabled=${disabled}
    onClick=${onPress}
    ...${held(onHold)}
    ...${rest}
  >${children}</button>`
}

/** What is playing, and redrawn whenever that changes: the Deck itself. */
export function useDeck() {
  const { deck } = useApp()
  const [, again] = useState(0)
  useEffect(() => deck.subscribe(() => again((n) => n + 1)), [deck])
  return deck
}

/** Redraws whenever what `prefs` keeps of categories or views changes. Returns `prefs`. */
export function usePrefs() {
  const { prefs } = useApp()
  const [, again] = useState(0)
  useEffect(() => prefs.subscribe(() => again((n) => n + 1)), [prefs])
  return prefs
}

/** The stills kept of channels, drawn again when one is kept. */
export function useFrames() {
  const { frames } = useApp()
  const [, again] = useState(0)
  useEffect(() => frames.subscribe(() => again((n) => n + 1)), [frames])
  return frames
}

/** Whether the window is a phone's: one column, the sections along the bottom. */
export function useNarrow() {
  // A phone held either way up: narrow, or too short to be anything else.
  const query = '(max-width: 760px), (max-height: 520px)'
  const [narrow, setNarrow] = useState(() => matchMedia(query).matches)
  useEffect(() => {
    const media = matchMedia(query)
    const on = () => setNarrow(media.matches)
    media.addEventListener('change', on)
    return () => media.removeEventListener('change', on)
  }, [])
  return narrow
}

/**
 * A panel over whatever is showing, which holds the focus and the remote
 * until it is closed: Back, or a tap outside it, calls `onClose`.
 */
export function Dialog({ title, onClose, children, wide = false }) {
  useActions(true, ({ action }) => {
    if (action !== Action.BACK) return false
    onClose()
    return true
  }, true)
  const box = useRef(null)
  // What had the focus is noted as the dialog is first drawn, before anything
  // (this dialog, or the page's own tidying of a focus left nowhere) moves it.
  const opener = useRef(undefined)
  if (opener.current === undefined) opener.current = document.activeElement
  useEffect(() => {
    if (box.current && !box.current.contains(document.activeElement)) focus(first(box.current))
    return () => {
      const was = opener.current
      if (was && was.isConnected && was.getClientRects().length) focus(was)
    }
  }, [])
  // What a dialog is for often arrives after it does (a plan is counted, a
  // share is looked up). The first time its main button can be pressed, the
  // focus goes to it, unless it has been moved off the ✕ meanwhile.
  const settled = useRef(false)
  useEffect(() => {
    if (settled.current || !box.current) return
    const main = box.current.querySelector('[data-focus="first"]:not([disabled])')
    if (!main) return
    settled.current = true
    const at = document.activeElement
    if (!box.current.contains(at) || at.closest('.dialog-head')) focus(main)
  })
  const outside = (event) => {
    if (event.target === event.currentTarget) onClose()
  }
  return html`<div class="dialog-shade" data-focus-scope onClick=${outside}>
    <div class=${`dialog ${wide ? 'wide' : ''}`} role="dialog" aria-modal="true" aria-label=${title} ref=${box}>
      <header class="dialog-head">
        <h2>${title}</h2>
        <${Button} kind="quiet" onPress=${onClose} label="Close">✕<//>
      </header>
      ${children}
    </div>
  </div>`
}

export function Spinner({ children }) {
  return html`<div class="waiting" role="status"><span class="spinner"></span><span>${children}</span></div>`
}

/** A headline, a sentence or two, and what can be done about it. */
export function Notice({ title, body, children, tone = '' }) {
  return html`<div class=${`notice ${tone}`} role="alert">
    <h2>${title}</h2>
    <p>${body}</p>
    ${children && html`<div class="row">${children}</div>`}
  </div>`
}

/** An ApiError, as a notice with a way to try again. */
export function Problem({ error, host, onRetry, children }) {
  const { title, body } = problem(error, host)
  return html`<${Notice} title=${title} body=${body} tone="bad">
    ${onRetry && html`<${Button} onPress=${onRetry} first>Try again<//>`}
    ${children}
  <//>`
}

/** A picture that may not load: `fallback` shows until it has, and if it never does. */
export function Picture({ src, alt = '', fallback, cls = '' }) {
  const [state, setState] = useState({ src, ok: false })
  const ok = state.src === src && state.ok
  return html`<span class=${`picture ${cls} ${ok ? 'loaded' : ''}`}>
    ${!ok && html`<span class="picture-fallback">${fallback}</span>`}
    ${src && html`<img src=${src} alt=${alt} loading="lazy" decoding="async"
      onLoad=${() => setState({ src, ok: true })} onError=${() => setState({ src, ok: false })} />`}
  </span>`
}

/** How far through something is, as a thin bar. */
export function Bar({ value }) {
  const part = Math.round(Math.min(1, Math.max(0, value)) * 1000) / 10
  return html`<span class="bar"><span class="bar-fill" style=${{ width: `${part}%` }}></span></span>`
}

/** The header of a screen opened on top of another: a way back, and a title. */
export function Header({ title, under, children }) {
  const { nav } = useApp()
  return html`<header class="header">
    <${Button} kind="quiet" onPress=${nav.back} label="Back">‹ Back<//>
    <div class="header-title">
      <h1>${title}</h1>
      ${under && html`<p>${under}</p>`}
    </div>
    ${children}
  </header>`
}
