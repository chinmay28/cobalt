// Settings: which portal this is and what it says of the account, where
// things are saved to, and the few other things there are to change.

import { html, useEffect, useState } from '../view.js'
import { useApp, useLoad, useSession, Button, Notice } from '../ui.js'
import { problem } from '../messages.js'
import { summary } from '../vps.js'
import { standingLine } from '../control.js'

/**
 * Where films and recordings are saved: the address, user and password of a
 * WebDAV share, tried out by the server when they are saved.
 */
function Share() {
  const { api, nav, info } = useApp()
  const [kept, setKept] = useState(null)
  const [draft, setDraft] = useState({ url: '', user: '', password: '', folder: '' })
  const [state, setState] = useState({ busy: false, error: null, done: '' })
  const [open, setOpen] = useState(false)

  const took = (got) => {
    setKept(got)
    setDraft({ url: got.url || '', user: got.user || '', password: '', folder: got.folder || '' })
  }
  useEffect(() => {
    let wanted = true
    api.sand().then((got) => wanted && took(got), () => wanted && setKept({ url: '' }))
    return () => {
      wanted = false
    }
  }, [])

  const save = async (event) => {
    event.preventDefault()
    setState({ busy: true, error: null, done: '' })
    try {
      took(await api.saveSand(draft))
      setState({ busy: false, error: null, done: 'Saved. The share answered and took a test file.' })
      setOpen(false)
    } catch (error) {
      setState({ busy: false, error, done: '' })
    }
  }
  const forget = async () => {
    setState({ busy: true, error: null, done: '' })
    try {
      await api.forgetSand()
      took({ url: '' })
      setState({ busy: false, error: null, done: 'Forgotten. Nothing that was saved has been touched.' })
    } catch (error) {
      setState({ busy: false, error, done: '' })
    }
  }
  const put = (name) => (event) => setDraft({ ...draft, [name]: event.target.value })
  const input = (name, label, hint, more = {}) => html`<label class="field">
    <span>${label}</span>
    <input type="text" name=${`sand-${name}`} data-focus autocomplete="off" autocapitalize="off" autocorrect="off" spellcheck=${false}
      value=${draft[name]} onInput=${put(name)} ...${more} />
    <span class="field-hint">${hint}</span>
  </label>`

  if (!kept) return html`<p class="muted">Looking…</p>`
  const set = !!kept.url
  const failed = state.error && problem(state.error)
  return html`
    ${set && !open && html`<dl class="facts">
      <dt>Share</dt><dd>${kept.url}</dd>
      <dt>User</dt><dd>${kept.user || '—'}</dd>
      <dt>Folder</dt><dd>${kept.folder || 'The top of the share'}</dd>
    </dl>`}
    ${!set && !open && html`<p class="muted">Films, whole series and recordings of live channels can be saved to SAND Harbor’s WebDAV share on your
      network. The Cobalt server fetches and sends them itself, so they carry on with this page closed.</p>`}
    ${state.done && html`<p class="good">${state.done}</p>`}
    ${open && html`<form class="form" onSubmit=${save} novalidate>
      ${input('url', 'Share address', 'As SAND shows it, for example http://sand.local:8080/dav/', { type: 'url', inputmode: 'url', placeholder: 'http://sand.local:8080/dav/' })}
      ${input('user', 'User name', 'The share’s user', { autocomplete: 'username' })}
      ${input('password', 'Password', set && kept.hasPassword ? 'Leave empty to keep the one already saved' : 'The share’s password', { type: 'password', autocomplete: 'current-password' })}
      ${input('folder', 'Folder', 'Where in the share to put things; made if it is not there', { placeholder: 'Cobalt' })}
      ${failed && html`<${Notice} title=${failed.title} body=${failed.body} tone="bad" />`}
      <div class="row">
        <button type="submit" class="button primary" data-focus disabled=${state.busy}>${state.busy ? 'Trying the share…' : 'Save and test'}</button>
        <${Button} onPress=${() => setOpen(false)}>Cancel<//>
        ${info.demoShare && html`<${Button} kind="quiet" onPress=${() => setDraft({ ...info.demoShare, folder: 'Cobalt' })}>Fill in the demo share<//>`}
      </div>
      ${info.demoShare && html`<p class="muted small">This server was started with <code>--demo</code>: it has a pretend share of its own to try
        saving with. What goes to it is held in memory and gone when the server stops.</p>`}
    </form>`}
    ${!open && html`<div class="row">
      <${Button} onPress=${() => setOpen(true)}>${set ? 'Change the share' : 'Set up a share'}<//>
      ${set && html`<${Button} onPress=${() => nav.push('downloads', {})}>Downloads and recordings<//>`}
      ${set && html`<${Button} kind="danger" onPress=${forget} disabled=${state.busy}>Forget the share<//>`}
    </div>`}`
}

/** Whether the portals are reached by way of a VPS, and the way to its screen. */
function Vps() {
  const { api, nav } = useApp()
  const { data } = useLoad((signal) => api.vps(signal), [])
  const line = data ? summary(data) : ''
  return html`
    <p class="muted">${line || 'Send everything Cobalt TV fetches from your portals through a server of your own, so that neither your internet provider sees it nor your portal sees your home.'}</p>
    <div class="row"><${Button} onPress=${() => nav.push('vps', {})}>${line ? 'VPS proxy' : 'Set up VPS proxy'}<//></div>
    ${data && data.ready && html`
      <p class="muted">${standingLine(data.control) || 'Several clients can go by one VPS. One of them, the primary, can narrow what the others list and see what they watched.'}</p>
      <div class="row"><${Button} onPress=${() => nav.push('control', {})}>Clients and restrictions<//></div>`}`
}

export function Settings() {
  const { api, nav, info } = useApp()
  const session = useSession()
  const { profile, account, cleartext, live } = session

  const edit = () => nav.push('editor', {
    profile,
    onDone: (saved) => saved && session.edited(saved),
    onRemoved: () => nav.reset('profiles'),
  })
  const signOut = async () => {
    await api.logout().catch(() => {})
    nav.reset('password')
  }
  const standalone = matchMedia('(display-mode: standalone), (display-mode: fullscreen)').matches || navigator.standalone === true
  const iphone = /iPhone|iPad|iPod/.test(navigator.userAgent) || (navigator.platform === 'MacIntel' && navigator.maxTouchPoints > 1)

  return html`<div class="column pad settings scroll">
    <h1>Settings</h1>
    <section>
      <h2>Portal</h2>
      <dl class="facts">
        <dt>Name</dt><dd>${profile.name}</dd>
        <dt>Address</dt><dd>${profile.portalUrl}</dd>
        <dt>MAC address</dt><dd>${profile.mac}</dd>
        <dt>Box model</dt><dd>${profile.model}</dd>
      </dl>
      ${cleartext && html`<${Notice} tone="warn" title="This portal is not encrypted"
        body="Its address starts with http://, so what is watched, and the MAC address that is the key to the account, cross the network between the Cobalt server and the portal in the clear. That is the portal's doing; most are like this." />`}
      <div class="row">
        <${Button} onPress=${edit} first>Edit this portal<//>
        <${Button} onPress=${() => nav.reset('profiles')}>Other portals<//>
        <${Button} onPress=${live.reload} disabled=${live.busy}>${live.busy ? 'Fetching channels…' : 'Fetch the channel list again'}<//>
      </div>
    </section>
    <section>
      <h2>Account</h2>
      ${account.length
        ? html`<dl class="facts">${account.map((f) => html`<dt>${f.name}</dt><dd>${f.value}</dd>`)}</dl>`
        : html`<p class="muted">The portal says nothing about the account.</p>`}
    </section>
    ${info.vps && html`<section>
      <h2>VPS proxy</h2>
      <${Vps} />
    </section>`}
    ${info.saves && html`<section>
      <h2>Save to SAND</h2>
      <${Share} />
    </section>`}
    <section>
      <h2>This screen</h2>
      <p class="muted">
        ${standalone
          ? 'Running as an installed app.'
          : iphone
            ? 'In Safari. Tap the Share button, then “Add to Home Screen”: Cobalt TV then opens as an app of its own, full screen, with no address bar.'
            : 'In a browser. Where the browser offers “Install” or “Add to Home Screen”, Cobalt TV opens as an app of its own, full screen. Most browsers offer that only over https or on the machine the server runs on.'}
      </p>
      <p class="muted">
        Favourites are kept by the portal. What was watched lately, where films were left, and which categories are pinned
        or hidden are kept by the Cobalt server, so every screen that opens this portal sees the same. Only which portal
        was open last, and whether lists show as posters or a grid, belong to this browser.
      </p>
    </section>
    <section>
      <h2>Cobalt TV</h2>
      <p class="muted">Server ${info.version}${info.demo ? ' · demo portal on' : ''}</p>
      <div class="row">
        <${Button} onPress=${() => nav.push('diagnostics', {})}>Diagnostics<//>
        ${info.password && html`<${Button} onPress=${signOut}>Sign out<//>`}
      </div>
    </section>
  </div>`
}
