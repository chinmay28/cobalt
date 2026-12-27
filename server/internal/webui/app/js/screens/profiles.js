// Before a portal is open: the server's password, the portals it knows, and
// the form that adds or changes one.

import { html, useEffect, useState } from '../view.js'
import { useApp, useLoad, Button, Problem, Spinner, Header, Notice } from '../ui.js'
import { problem, fieldProblem } from '../messages.js'
import { formatMac, pushHex, rubOut, MAG_PREFIX } from '../mac.js'
import { opensAtStart } from '../opening.js'

/** The MAC the demo portal is opened with: any but the one it turns away. */
const DEMO_MAC = '00:1A:79:00:00:01'

const hostOf = (url) => {
  try {
    return new URL(url).host
  } catch {
    return url
  }
}

/** Whether this is Safari on an iPhone or iPad, not yet opened from the home screen. */
function onPhoneInSafari() {
  const apple = /iPhone|iPad|iPod/.test(navigator.userAgent) || (navigator.platform === 'MacIntel' && navigator.maxTouchPoints > 1)
  return apple && navigator.standalone !== true && !matchMedia('(display-mode: standalone)').matches
}

export function Password() {
  const { api, nav } = useApp()
  const [password, setPassword] = useState('')
  const [state, setState] = useState({ busy: false, error: null })
  const submit = async (event) => {
    event.preventDefault()
    setState({ busy: true, error: null })
    try {
      await api.login(password)
      nav.reset('profiles', { resume: true })
    } catch (error) {
      setState({ busy: false, error })
    }
  }
  return html`<form class="panel narrow" onSubmit=${submit}>
    <img class="mark" src="/icons/icon-192.png" alt="" />
    <h1>Cobalt TV</h1>
    <p class="muted">This server asks for its password.</p>
    <label class="field">
      <span>Password</span>
      <input type="password" name="password" autocomplete="current-password" data-focus="first"
        value=${password} onInput=${(e) => setPassword(e.target.value)} />
      ${state.error && html`<span class="field-error">${problem(state.error).title}. ${problem(state.error).body}</span>`}
    </label>
    <button type="submit" class="button primary" data-focus disabled=${state.busy}>Sign in</button>
  </form>`
}

/**
 * The portals this server knows. With `resume`, as the page starts, it goes
 * straight to the portal that was open last, or to the only one there is;
 * Settings has the way back here, to add or choose another.
 */
export function Profiles({ resume, active }) {
  const { api, nav, info, prefs } = useApp()
  const { data, error, busy, reload } = useLoad((signal) => api.profiles(signal), [])
  const [adding, setAdding] = useState(false)
  const [went, setWent] = useState(false)

  useEffect(() => {
    if (!data || went || !resume) return
    setWent(true)
    const opened = opensAtStart(data, prefs.profile)
    if (!opened) return
    // The only portal, opened for the first time here: nothing was on to go back to.
    const resumed = opened.id === prefs.profile
    prefs.profile = opened.id
    nav.reset('home', { profile: opened, resumed })
  }, [data])

  // Portals are the server's, so one added from a phone turns up on the TV:
  // look again every few seconds while this is the screen showing.
  useEffect(() => {
    if (!active) return undefined
    const timer = setInterval(reload, 5000)
    return () => clearInterval(timer)
  }, [active])

  const open = (profile) => {
    prefs.profile = profile.id
    nav.reset('home', { profile })
  }
  const demo = async () => {
    setAdding(true)
    try {
      open(await api.createProfile({ name: 'Demo portal', portalUrl: info.demo, mac: DEMO_MAC }))
    } catch (failure) {
      setAdding(false)
      nav.toast(problem(failure).title)
    }
  }

  if (!data && error) return html`<div class="panel"><${Problem} error=${error} onRetry=${reload} /></div>`
  if (!data || (resume && !went)) return html`<div class="panel"><${Spinner}>Looking for portals…<//></div>`

  const hasDemo = info.demo && data.some((p) => p.portalUrl === info.demo)
  return html`<div class="panel">
    <header class="brand">
      <img class="mark" src="/icons/icon-192.png" alt="" />
      <div>
        <h1>Cobalt TV</h1>
        <p class="muted">${data.length ? 'Choose a portal' : 'Add the portal your provider gave you'}</p>
      </div>
    </header>
    ${data.length === 0 && html`<p class="hint">
      A portal is a web address and a MAC address. They are easier to type on a phone or a laptop than with a
      remote: open <strong>${location.origin}</strong> on one that is on this network, add the portal there,
      and it will appear here.
    </p>`}
    <ul class="profiles">
      ${data.map((p, i) => html`<li key=${p.id}>
        <${Button} kind="card" first=${i === 0} onPress=${() => open(p)}>
          <strong>${p.name || hostOf(p.portalUrl)}</strong>
          <span class="muted">${hostOf(p.portalUrl)} · ${p.mac}</span>
        <//>
        <${Button} kind="quiet" onPress=${() => nav.push('editor', { profile: p, onDone: reload })} label=${`Edit ${p.name}`}>Edit<//>
      </li>`)}
    </ul>
    <div class="row">
      <${Button} kind=${data.length ? '' : 'primary'} first=${data.length === 0}
        onPress=${() => nav.push('editor', { onDone: reload })}>Add a portal<//>
      ${info.demo && !hasDemo && html`<${Button} onPress=${demo} disabled=${adding}>Try the demo portal<//>`}
      ${info.vps && data.length > 0 && html`<${Button} kind="quiet" onPress=${() => nav.push('vps', {})}>VPS proxy<//>`}
    </div>
    ${onPhoneInSafari() && html`<p class="hint">To have Cobalt TV as an app: tap <strong>Share</strong>, then <strong>Add to Home
      Screen</strong>. It opens from there full screen, with no address bar.</p>`}
    <p class="faint small version">Cobalt TV ${info.version}</p>
    ${info.demo && html`<p class="muted small">This server was started with <code>--demo</code>: it carries a pretend portal of its own, with test-card channels and films, for trying things out.</p>`}
  </div>`
}

const FIELDS = [
  { name: 'name', label: 'Name', hint: 'What to call it here', placeholder: 'Living room' },
  { name: 'portalUrl', label: 'Portal address', hint: 'As your provider gave it; it usually ends in /c/', placeholder: 'http://portal.example.com/c/', type: 'url' },
  { name: 'mac', label: 'MAC address', hint: 'The one registered with your provider', placeholder: '00:1A:79:12:34:56' },
]
const MORE = [
  { name: 'model', label: 'Box model', hint: 'What the portal is told this is', placeholder: 'MAG250' },
  { name: 'serial', label: 'Serial number', hint: 'Only if your provider checks it' },
  { name: 'deviceId', label: 'Device ID', hint: 'Only if your provider checks it' },
  { name: 'deviceId2', label: 'Device ID 2', hint: 'Only if your provider checks it' },
  { name: 'signature', label: 'Signature', hint: 'Only if your provider checks it' },
]

/** Adds a portal, or changes or removes `profile`. `onDone()` when anything was saved. */
export function Editor({ profile, onDone, onRemoved }) {
  const { api, nav, prefs, book, frames } = useApp()
  const [draft, setDraft] = useState(() => {
    const from = profile || {}
    const d = {}
    for (const f of [...FIELDS, ...MORE]) d[f.name] = from[f.name] || ''
    return d
  })
  const [more, setMore] = useState(() => !!profile && MORE.some((f) => f.name !== 'model' && profile[f.name]))
  const [state, setState] = useState({ busy: false, error: null })
  const [sure, setSure] = useState(false)
  const fields = (state.error && state.error.fields) || {}

  const save = async (event) => {
    event.preventDefault()
    setState({ busy: true, error: null })
    try {
      const saved = profile ? await api.updateProfile(profile.id, draft) : await api.createProfile(draft)
      if (onDone) onDone(saved)
      nav.back()
    } catch (error) {
      setState({ busy: false, error })
    }
  }
  const remove = async () => {
    if (!sure) return setSure(true)
    setState({ busy: true, error: null })
    try {
      await api.deleteProfile(profile.id)
      prefs.forget(profile.id)
      frames.forget(profile.id)
      book.clear(profile.id)
      if (onRemoved) return onRemoved()
      if (onDone) onDone(null)
      nav.back()
    } catch (error) {
      setState({ busy: false, error })
    }
    return undefined
  }

  const put = (name, value) => setDraft((d) => ({ ...d, [name]: value }))
  // A colon that was rubbed out would be put straight back: the digit before it goes instead.
  const typeMac = (value) => setDraft((d) => {
    const next = formatMac(value)
    return { ...d, mac: value.length < d.mac.length && next === d.mac ? rubOut(d.mac) : next }
  })
  const field = (f, first) => html`<label class="field" key=${f.name}>
    <span>${f.label}</span>
    <input type=${f.type || 'text'} name=${f.name} data-focus=${first ? 'first' : ''} placeholder=${f.placeholder || ''}
      autocomplete="off" autocapitalize=${f.name === 'name' ? 'words' : f.name === 'mac' ? 'characters' : 'off'} autocorrect="off" spellcheck=${false}
      inputmode=${f.type === 'url' ? 'url' : undefined}
      aria-invalid=${fields[f.name] ? 'true' : undefined}
      value=${draft[f.name]} onInput=${(e) => (f.name === 'mac' ? typeMac(e.target.value) : put(f.name, e.target.value))} />
    ${fields[f.name]
      ? html`<span class="field-error">${fieldProblem(fields[f.name])}</span>`
      : html`<span class="field-hint">${f.hint}</span>`}
  </label>
  ${f.name === 'mac' && html`<div class="hexpad" role="group" aria-label="Keys for the MAC address" data-focus-group>
    ${'0123456789ABCDEF'.split('').map((k) => html`<button type="button" class="button hex" key=${k} data-focus
      onClick=${() => put('mac', pushHex(draft.mac, k))}>${k}</button>`)}
    <button type="button" class="button hex wide" data-focus aria-label="Rub out" onClick=${() => put('mac', rubOut(draft.mac))}>⌫</button>
    <button type="button" class="button hex wide" data-focus onClick=${() => put('mac', MAG_PREFIX)}>00:1A:79:…</button>
  </div>`}`

  const other = state.error && state.error.code !== 'INVALID_PROFILE' ? problem(state.error) : null
  return html`<div class="page">
    <${Header} title=${profile ? 'Edit portal' : 'Add a portal'} />
    <form class="panel form" onSubmit=${save} novalidate>
      ${FIELDS.map((f, i) => field(f, i === 0))}
      ${more
        ? MORE.map((f) => field(f, false))
        : html`<${Button} kind="quiet" onPress=${() => setMore(true)}>More: box model, serial number, device IDs…<//>`}
      ${other && html`<${Notice} title=${other.title} body=${other.body} tone="bad" />`}
      <div class="row">
        <button type="submit" class="button primary" data-focus disabled=${state.busy}>Save</button>
        <${Button} onPress=${nav.back}>Cancel<//>
        ${profile && html`<${Button} kind="danger" onPress=${remove} disabled=${state.busy}>
          ${sure ? 'Really remove it?' : 'Remove this portal'}
        <//>`}
      </div>
    </form>
  </div>`
}
