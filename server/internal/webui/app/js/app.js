// Cobalt TV in a browser: the screens, one on top of another, what is
// playing, and the remote.

import { html, render, useEffect, useMemo, useRef, useState } from './view.js'
import { Api } from './api.js'
import { Action, actionOf, fieldKeeps } from './keys.js'
import { move, ensureFocus, focus } from './spatial.js'
import { Prefs } from './prefs.js'
import { ResumeBook } from './resume.js'
import { Kept } from './kept.js'
import { Frames } from './frames.js'
import { Deck } from './deck.js'
import { watchHolds, KeyHold } from './hold.js'
import { App, Problem, Spinner, Sessions } from './ui.js'
import { Password, Profiles, Editor } from './screens/profiles.js'
import { Home } from './screens/home.js'
import { Player } from './screens/player.js'
import { List } from './screens/library.js'
import { Categories } from './screens/categories.js'
import { Downloads } from './screens/downloads.js'
import { Diagnostics } from './screens/diagnostics.js'
import { Vps } from './screens/vps.js'
import { Control, PolicyEditor, Watched } from './screens/control.js'

const SCREENS = {
  password: Password, profiles: Profiles, editor: Editor, home: Home, list: List,
  categories: Categories, downloads: Downloads, diagnostics: Diagnostics, vps: Vps,
  control: Control, policy: PolicyEditor, watched: Watched,
}

/** Storage that is always there: the browser's, or nothing kept if it refuses. */
function storage() {
  try {
    localStorage.getItem('cobalt.profile')
    return localStorage
  } catch {
    const kept = new Map()
    return { getItem: (k) => (kept.has(k) ? kept.get(k) : null), setItem: (k, v) => kept.set(k, v), removeItem: (k) => kept.delete(k) }
  }
}

const isField = (el) => !!el && (el.tagName === 'INPUT' || el.tagName === 'TEXTAREA')

let serial = 0

function Root() {
  const [info, setInfo] = useState(null)
  const [failure, setFailure] = useState(null)
  const [stack, setStack] = useState([])
  const [toast, setToast] = useState(null)
  const [turn, setTurn] = useState(0)
  const [, redraw] = useState(0)
  const actions = useRef([]).current
  const stackRef = useRef(stack)
  stackRef.current = stack

  const app = useMemo(() => {
    const api = new Api()
    const deck = new Deck({ history, depth: () => stackRef.current.length })
    const kept = new Kept(storage(), (profileId, name, json) => api.keep(profileId, name, json))
    const nav = {
      /** Opens a screen on top of the one showing. */
      push(name, props = {}) {
        const next = [...stackRef.current, { key: ++serial, name, props, opener: document.activeElement }]
        history.pushState({ depth: next.length - 1, deck: deck.full }, '')
        stackRef.current = next
        setStack(next)
      },
      /** Closes whatever is on top: the screen showing, or what is playing full screen. */
      back() {
        if (deck.full || stackRef.current.length > 1) history.back()
      },
      /** Starts over from one screen, with nothing under it and nothing playing. */
      reset(name, props = {}) {
        const steps = stackRef.current.length - 1 + (deck.full ? 1 : 0)
        deck.current = null
        deck.full = false
        deck.changed()
        if (steps > 0) history.go(-steps)
        const next = [{ key: ++serial, name, props, opener: null }]
        stackRef.current = next
        setStack(next)
      },
      toast(text) {
        setToast({ text, key: ++serial })
      },
    }
    return { api, nav, actions, kept, deck, frames: new Frames(storage()), prefs: new Prefs(kept), book: new ResumeBook(kept), sessions: new Sessions() }
  }, [])
  const { deck } = app
  useEffect(() => deck.subscribe(() => redraw((n) => n + 1)), [deck])

  // The server lost track of who this is (it was restarted, or a month went
  // by): whatever was asked for, the answer is its password screen.
  useEffect(() => {
    const call = app.api.call.bind(app.api)
    app.api.call = async (...args) => {
      try {
        return await call(...args)
      } catch (error) {
        if (error.code === 'PASSWORD_REQUIRED' && stackRef.current[0]?.name !== 'password') app.nav.reset('password')
        throw error
      }
    }
  }, [app])

  // What the server is, then where to begin.
  useEffect(() => {
    let live = true
    setFailure(null)
    app.api.info().then(
      (got) => {
        if (!live) return
        setInfo(got)
        if (got.password && !got.signedIn) app.nav.reset('password')
        else app.nav.reset('profiles', { resume: true })
      },
      (error) => live && setFailure(error),
    )
    return () => {
      live = false
    }
  }, [app, turn])

  // The browser's own Back, and a phone's, close what is on top.
  useEffect(() => {
    history.replaceState({ depth: 0, deck: false }, '')
    const onPop = (event) => {
      const state = event.state || {}
      const depth = Number.isInteger(state.depth) ? state.depth : 0
      if (depth + 1 < stackRef.current.length) {
        stackRef.current = stackRef.current.slice(0, depth + 1)
        setStack(stackRef.current)
      }
      deck.popped(state)
    }
    addEventListener('popstate', onPop)
    return () => removeEventListener('popstate', onPop)
  }, [])

  // A finger held down, or a right click.
  useEffect(() => watchHolds(document), [])

  // The remote.
  useEffect(() => {
    const keys = new KeyHold()
    const onKey = (event) => {
      const got = actionOf(event)
      if (!got) return
      const field = isField(document.activeElement)
      if (field && fieldKeeps(event, got.action)) return
      document.body.classList.add('keys')
      for (let i = actions.length - 1; i >= 0; i--) {
        if (actions[i](got, event)) {
          event.preventDefault()
          return
        }
        if (actions[i].modal) break
      }
      switch (got.action) {
        case Action.UP: case Action.DOWN: case Action.LEFT: case Action.RIGHT:
          move(got.action)
          event.preventDefault()
          break
        case Action.SELECT: {
          const el = document.activeElement
          if (field || !el || !el.matches('[data-focus]')) break
          // What can be held waits to see whether it is: pressed and let go
          // is a press, kept down is a hold.
          if (el.matches('[data-hold]') && typeof el.onholdpress === 'function') {
            event.preventDefault()
            if (!event.repeat) {
              keys.down(event.key || event.keyCode, {
                tap: () => el.isConnected && el.click(),
                hold: () => el.isConnected && el.onholdpress(),
              })
            }
            break
          }
          // A button answers Enter by itself; a field's form does. Anything
          // else, and a remote whose OK is not Enter, is pressed here.
          if (event.key !== 'Enter' || el.tagName !== 'BUTTON') {
            el.click()
            event.preventDefault()
          }
          break
        }
        case Action.BACK:
          app.nav.back()
          event.preventDefault()
          break
        default:
      }
    }
    const onKeyUp = (event) => keys.up(event.key || event.keyCode)
    const onPointer = () => document.body.classList.remove('keys')
    const onBlur = () => keys.cancel()
    addEventListener('keydown', onKey)
    addEventListener('keyup', onKeyUp)
    addEventListener('pointerdown', onPointer)
    addEventListener('blur', onBlur)
    return () => {
      removeEventListener('keydown', onKey)
      removeEventListener('keyup', onKeyUp)
      removeEventListener('pointerdown', onPointer)
      removeEventListener('blur', onBlur)
    }
  }, [app, actions])

  // The focus is always somewhere: when a screen opens, closes, or changes
  // under it, whatever had the focus may be gone.
  const top = stack[stack.length - 1]
  // Full, and with no screen opened on top of it, the deck is what is in hand.
  const deckOnTop = !!deck.current && deck.full && stack.length <= deck.above
  const shownBefore = useRef(null)
  const openerOf = useRef(null)
  useEffect(() => {
    const before = shownBefore.current
    shownBefore.current = top ? top.key : null
    // Closed back to this one: the focus returns to what opened the other.
    if (before && top && before !== top.key && openerOf.current?.under === top.key) {
      const opener = openerOf.current.el
      if (opener && opener.isConnected && opener.getClientRects().length) focus(opener)
    }
    openerOf.current = top && stack.length > 1 ? { under: stack[stack.length - 2].key, el: top.opener } : null
    ensureFocus()
  }, [top && top.key])
  // Leaving the full screen, the focus goes back to whatever had it.
  const beforeDeck = useRef(null)
  useEffect(() => {
    if (deckOnTop) {
      beforeDeck.current = document.activeElement
      if (document.activeElement && document.activeElement !== document.body) document.activeElement.blur()
    } else {
      const was = beforeDeck.current
      beforeDeck.current = null
      if (was && was.isConnected && was.getClientRects().length) focus(was)
    }
    ensureFocus()
  }, [deckOnTop])
  useEffect(() => {
    let queued = false
    const observer = new MutationObserver(() => {
      if (queued) return
      queued = true
      requestAnimationFrame(() => {
        queued = false
        ensureFocus()
      })
    })
    observer.observe(document.getElementById('app'), { childList: true, subtree: true, attributes: true, attributeFilter: ['hidden', 'disabled'] })
    return () => observer.disconnect()
  }, [])

  useEffect(() => {
    if (!toast) return undefined
    const timer = setTimeout(() => setToast(null), 3500)
    return () => clearTimeout(timer)
  }, [toast])

  if (failure) {
    return html`<div class="screen centred" data-focus-scope>
      <${Problem} error=${failure} onRetry=${() => setTurn((t) => t + 1)} />
    </div>`
  }
  if (!info || !stack.length) {
    return html`<div class="boot"><img class="boot-logo" src="/icons/icon-192.png" alt="" /><${Spinner}>Starting…<//></div>`
  }
  const screen = (entry, index) => {
    const Screen = SCREENS[entry.name]
    const last = index === stack.length - 1
    const active = last && !deckOnTop
    const over = !!deck.current && deck.full && index >= deck.above
    return html`<div class=${`screen screen-${entry.name} ${over ? 'over-deck' : ''}`} key=${entry.key} hidden=${!last}
      data-focus-scope=${active ? '' : undefined}>
      <${Screen} ...${entry.props} active=${active} />
    </div>`
  }
  return html`<${App.Provider} value=${{ ...app, info }}>
    ${stack.map(screen)}
    <${Player} active=${deckOnTop} />
    ${toast && html`<div class="toast" role="status" key=${toast.key}>${toast.text}</div>`}
  <//>`
}

const mount = document.getElementById('app')
mount.textContent = ''
render(html`<${Root} />`, mount)
