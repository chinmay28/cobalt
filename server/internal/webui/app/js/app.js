// Cobalt TV in a browser: the screens, one on top of another, and the remote.

import { html, render, useEffect, useMemo, useRef, useState } from './view.js'
import { Api } from './api.js'
import { Action, actionOf, fieldKeeps } from './keys.js'
import { move, ensureFocus, focus } from './spatial.js'
import { Prefs } from './prefs.js'
import { ResumeBook } from './resume.js'
import { App, Problem, Spinner, Sessions } from './ui.js'
import { Password, Profiles, Editor } from './screens/profiles.js'
import { Home } from './screens/home.js'
import { Player } from './screens/player.js'
import { List } from './screens/library.js'

const SCREENS = { password: Password, profiles: Profiles, editor: Editor, home: Home, player: Player, list: List }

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
  const actions = useRef([]).current
  const stackRef = useRef(stack)
  stackRef.current = stack

  const app = useMemo(() => {
    const api = new Api()
    const kept = storage()
    const nav = {
      /** Opens a screen on top of the one showing. */
      push(name, props = {}) {
        const next = [...stackRef.current, { key: ++serial, name, props, opener: document.activeElement }]
        history.pushState({ depth: next.length - 1 }, '')
        stackRef.current = next
        setStack(next)
      },
      /** Closes the screen showing, back to the one under it. */
      back() {
        if (stackRef.current.length > 1) history.back()
      },
      /** Starts over from one screen, with nothing under it. */
      reset(name, props = {}) {
        const depth = stackRef.current.length - 1
        if (depth > 0) history.go(-depth)
        const next = [{ key: ++serial, name, props, opener: null }]
        stackRef.current = next
        setStack(next)
      },
      toast(text) {
        setToast({ text, key: ++serial })
      },
    }
    return { api, nav, actions, prefs: new Prefs(kept), book: new ResumeBook(kept), sessions: new Sessions() }
  }, [])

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

  // The browser's own Back, and a phone's, close the screen showing.
  useEffect(() => {
    history.replaceState({ depth: 0 }, '')
    const onPop = (event) => {
      const depth = event.state && Number.isInteger(event.state.depth) ? event.state.depth : 0
      setStack((s) => (depth + 1 < s.length ? s.slice(0, depth + 1) : s))
    }
    addEventListener('popstate', onPop)
    return () => removeEventListener('popstate', onPop)
  }, [])

  // The remote.
  useEffect(() => {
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
      }
      switch (got.action) {
        case Action.UP: case Action.DOWN: case Action.LEFT: case Action.RIGHT:
          move(got.action)
          event.preventDefault()
          break
        case Action.SELECT: {
          // A button answers Enter by itself; a field's form does. Anything
          // else, and a remote whose OK is not Enter, is pressed here.
          const el = document.activeElement
          if (field) break
          if (el && el.matches('[data-focus]') && (event.key !== 'Enter' || el.tagName !== 'BUTTON')) {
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
    const onPointer = () => document.body.classList.remove('keys')
    addEventListener('keydown', onKey)
    addEventListener('pointerdown', onPointer)
    return () => {
      removeEventListener('keydown', onKey)
      removeEventListener('pointerdown', onPointer)
    }
  }, [app, actions])

  // The focus is always somewhere: when a screen opens, closes, or changes
  // under it, whatever had the focus may be gone.
  const top = stack[stack.length - 1]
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
  return html`<${App.Provider} value=${{ ...app, info }}>
    ${stack.map((entry, index) => {
      const Screen = SCREENS[entry.name]
      const active = index === stack.length - 1
      return html`<div class=${`screen screen-${entry.name}`} key=${entry.key} hidden=${!active} data-focus-scope=${active ? '' : undefined}>
        <${Screen} ...${entry.props} active=${active} />
      </div>`
    })}
    ${toast && html`<div class="toast" role="status" key=${toast.key}>${toast.text}</div>`}
  <//>`
}

const mount = document.getElementById('app')
mount.textContent = ''
render(html`<${Root} />`, mount)
