// Going by a VPS: which machine, the key to add to it, the setting up as it
// goes along, and then how it stands.

import { html, useEffect, useRef, useState } from '../view.js'
import { useApp, Bar, Button, Header, Notice, Problem, Spinner } from '../ui.js'
import { problem } from '../messages.js'
import { addCommand, copy, stage, target } from '../vps.js'

const MARKS = { done: '✓', running: '…', failed: '✕', waiting: '' }

/** Text to be copied, whole and selectable, with a button that does it. */
function Copyable({ text, label, first }) {
  const { nav } = useApp()
  const take = async () => nav.toast((await copy(text)) ? 'Copied.' : 'This browser won’t copy. Select the text and copy it by hand.')
  return html`<div class="copyable">
    <code class="wrap">${text}</code>
    <${Button} onPress=${take} first=${first} kind=${first ? 'primary' : ''}>${label}<//>
  </div>`
}

function Aim({ status, onDone, onCancel }) {
  const { api } = useApp()
  const { host, port, user } = status.target
  const [draft, setDraft] = useState({ host: host || '', port: port ? String(port) : '22', user: user || 'root' })
  const [state, setState] = useState({ busy: false, error: null })
  const fields = (state.error && state.error.fields) || {}
  const save = async (event) => {
    event.preventDefault()
    setState({ busy: true, error: null })
    try {
      onDone(await api.aimVps(target(draft)))
    } catch (error) {
      setState({ busy: false, error })
    }
  }
  const input = (name, label, hint, more = {}) => html`<label class="field">
    <span>${label}</span>
    <input type="text" name=${`vps-${name}`} autocomplete="off" autocapitalize="off" autocorrect="off" spellcheck=${false}
      data-focus=${name === 'host' ? 'first' : ''} aria-invalid=${fields[name] ? 'true' : undefined}
      value=${draft[name]} onInput=${(e) => {
        setDraft({ ...draft, [name]: e.target.value })
        if (fields[name]) setState({ busy: false, error: null })
      }} ...${more} />
    <span class=${fields[name] ? 'field-error' : 'field-hint'}>${fields[name] ? (fields[name] === 'required' ? 'This is needed' : 'That doesn’t look right') : hint}</span>
  </label>`
  const failed = state.error && !Object.keys(fields).length && problem(state.error)
  return html`<form class="form" onSubmit=${save} novalidate>
    <p class="muted">Everything Cobalt TV fetches from your portals can go by a small server of yours somewhere else, over SSH. Your
      internet provider then sees one encrypted connection, and your portal sees the VPS’s address in place of yours. Any Debian or
      Ubuntu VPS will do.</p>
    <p class="muted">Between the VPS and your portal it is as it was: plain where the portal is plain. Whoever runs the VPS could see
      it, and your MAC address.</p>
    ${input('host', 'VPS address', 'Its IP address or name', { inputmode: 'url', placeholder: '203.0.113.7' })}
    ${input('port', 'SSH port', '22 unless you changed it', { inputmode: 'numeric' })}
    ${input('user', 'User', 'root, or one that can use sudo without a password')}
    ${failed && html`<${Notice} title=${failed.title} body=${failed.body} tone="bad" />`}
    <div class="row">
      <button type="submit" class="button primary" data-focus disabled=${state.busy}>${state.busy ? 'Making a key…' : 'Next'}</button>
      ${onCancel && html`<${Button} onPress=${onCancel}>Cancel<//>`}
    </div>
  </form>`
}

function Key({ status, onStart, onAim, busy }) {
  const { host, user, port } = status.target
  return html`<div>
    <h2>Add this key to the VPS</h2>
    <p class="muted">It goes on a line of its own in <code>~/.ssh/authorized_keys</code> of <strong>${user}</strong> on
      <strong> ${host}${port === 22 ? '' : `, port ${port}`}</strong>. Many hosts also let you paste it on their website.</p>
    <${Copyable} text=${status.publicKey} label="Copy the key" first />
    <details class="more">
      <summary data-focus>Or a command that adds it</summary>
      <p class="muted">Paste it into a terminal that is signed in to the VPS.</p>
      <${Copyable} text=${addCommand(status.publicKey)} label="Copy the command" />
    </details>
    <details class="more" open=${!matchMedia('(pointer: coarse)').matches}>
      <summary data-focus>Or scan it with a phone</summary>
      <img class="qr" src=${`/api/vps/key.png?${encodeURIComponent(status.publicKey.slice(-24))}`} alt="The key as a QR code" />
    </details>
    <p class="muted">While it is being set up the key can do anything on the VPS. When that is done it is taken out again, and
      replaced by one that can carry connections and do nothing else. Stop anything that is playing first: your portal is tried from
      the VPS, and may allow only one screen.</p>
    <div class="row">
      <${Button} kind="primary" onPress=${onStart} disabled=${busy}>I’ve added it<//>
      <${Button} onPress=${onAim}>Change the VPS<//>
    </div>
  </div>`
}

function Steps({ setup }) {
  return html`<div class="setup" role="status">
    <div class="setup-head"><strong>${setup.phase === 'failed' ? 'Stopped' : 'Setting up'}</strong><span class="muted">${setup.percent}%</span></div>
    <div role="progressbar" aria-valuemin="0" aria-valuemax="100" aria-valuenow=${setup.percent}><${Bar} value=${setup.percent / 100} /></div>
    <ol class="steps">
      ${setup.steps.map((s) => html`<li key=${s.id} class=${s.state}>
        <span class="step-mark" aria-label=${s.state}>${MARKS[s.state]}</span>
        <span>${s.title}${s.state === 'running' && setup.note && html`<span class="muted small step-note">${setup.note}</span>`}</span>
      </li>`)}
    </ol>
  </div>`
}

function Standing({ status, act, busy, onAgain }) {
  const { nav } = useApp()
  const [sure, setSure] = useState('')
  const { on, tunnel, mirror, setup } = status
  // Going straight is for the primary client, or one it allows.
  const held = on && status.control && !status.control.mayLeave
  const time = (iso) => new Date(iso).toLocaleString([], { dateStyle: 'medium', timeStyle: 'short' })
  // Going straight out again is what all of this is there to prevent: it is asked about first.
  if (sure && on) {
    const forget = sure === 'forget'
    return html`<${Notice} key="sure" tone="warn" title=${forget ? 'Forget the VPS?' : 'Switch the proxy off?'}
      body="It is still on. Once it is off, your portals are reached straight from home, and your internet provider can see it.">
      <${Button} kind="danger" disabled=${busy} onPress=${() => {
        setSure('')
        act((api) => (forget ? api.forgetVps() : api.switchVps(false)))
      }}>${forget ? 'Yes, forget it' : 'Yes, switch it off'}<//>
      <${Button} first onPress=${() => setSure('')}>Keep it on<//>
    <//>`
  }
  return html`<div>
    ${on && tunnel && !tunnel.up
      ? html`<${Notice} tone="warn" title="The tunnel is down" body=${`Nothing plays until it is back, and nothing goes round it. It is being tried again.${tunnel.failure ? ` (${tunnel.failure})` : ''}`} />`
      : on
        ? html`<${Notice} tone="good" title="Everything goes by the VPS" body="Channels, films, pictures and downloads. If the tunnel drops they stop; they never go straight from home by themselves." />`
        : html`<${Notice} title="Switched off" body="Your portals are reached straight from home." />`}
    ${setup && setup.warning === 'KEY_LEFT' && html`<${Notice} tone="warn" title="Take the key off the VPS"
      body=${`It could not be removed from ${status.target.user}’s authorized_keys, so it can still change the VPS. Remove the line that ends in “${status.publicKey.split(' ')[2]}”.`} />`}
    <dl class="facts">
      <dt>VPS</dt><dd>${status.target.host}</dd>
      ${on && html`<dt>Tunnel</dt><dd>${tunnel && tunnel.up ? `Up since ${time(tunnel.since)}` : 'Down'}</dd>`}
      <dt>Its key</dt><dd>${status.fingerprint}</dd>
      <dt>Cobalt TV there</dt><dd>${status.version}</dd>
      <dt>Settings copied</dt><dd>${mirror.at ? time(mirror.at) : '—'}${mirror.failure ? ` · then: ${mirror.failure}` : ''}</dd>
    </dl>
    <div class="row">
      ${on
        ? html`<${Button} first onPress=${() => nav.push('diagnostics', {})}>See where things go<//>`
        : html`<${Button} first kind="primary" onPress=${() => act((api) => api.switchVps(true))} disabled=${busy}>Switch it on<//>`}
      <${Button} onPress=${onAgain} disabled=${busy}>Upgrade or set up again<//>
      <${Button} onPress=${() => nav.push('control', {})}>Clients and restrictions<//>
      ${on && !held && html`<${Button} kind="danger" disabled=${busy} onPress=${() => setSure('off')}>Switch it off<//>`}
      ${!held && html`<${Button} kind="danger" disabled=${busy} onPress=${() => (on ? setSure('forget') : act((api) => api.forgetVps()))}>Forget the VPS<//>`}
    </div>
    ${held && html`<p class="muted">Only the primary client, or a client the primary allows, can switch the proxy off or forget the
      VPS. See “Clients and restrictions”.</p>`}
    <details class="more">
      <summary data-focus>The Cobalt TV on the VPS</summary>
      <p class="muted">It has a copy of your portals and what is remembered for them, and answers only on the VPS itself. It is a
        spare: leave it closed while this one is playing, for your portal may allow only one screen. To open it from a computer whose
        own key is on the VPS, run this there, then open <code>http://localhost:8127</code>:</p>
      <${Copyable} text=${`ssh -N -L 8127:127.0.0.1:${status.port} -p ${status.target.port} ${status.target.user}@${status.target.host}`} label="Copy the command" />
      <p class="muted">Its password:</p>
      <${Copyable} text=${status.password || ''} label="Copy the password" />
    </details>
  </div>`
}

export function Vps() {
  const { api } = useApp()
  const [status, setStatus] = useState(null)
  const [error, setError] = useState(null)
  const [want, setWant] = useState('')
  const [busy, setBusy] = useState(false)
  const [turn, setTurn] = useState(0)
  const at = status && stage(status, want)
  const moving = at === 'running' || at === 'asking'
  const alive = useRef(true)
  useEffect(() => () => {
    alive.current = false
  }, [])

  // Looked at again and again: every second while it is being set up, and now
  // and then after, for a tunnel comes and goes by itself.
  useEffect(() => {
    const abort = new AbortController()
    let timer
    const look = async () => {
      try {
        const got = await api.vps(abort.signal)
        if (abort.signal.aborted) return
        setStatus(got)
        setError(null)
      } catch (e) {
        if (abort.signal.aborted) return
        setError(e)
      }
      timer = setTimeout(look, moving ? 1000 : 5000)
    }
    look()
    return () => {
      abort.abort()
      clearTimeout(timer)
    }
  }, [moving, turn])

  /** Does something about it, and shows how it then stands. */
  const act = async (run, then = '') => {
    setBusy(true)
    try {
      const got = await run(api)
      if (!alive.current) return
      setStatus(got)
      setWant(then)
      setError(null)
      setTurn((n) => n + 1)
    } catch (e) {
      if (alive.current) setError(e)
    } finally {
      if (alive.current) setBusy(false)
    }
  }
  const start = () => act((a) => a.setUpVps())
  const failed = at === 'failed' && problem({ code: status.setup.failure.code, detail: status.setup.failure.detail })

  return html`<div class="page">
    <${Header} title="VPS proxy" />
    <div class="column pad scroll vps">
      ${!status && !error && html`<${Spinner}>Looking…<//>`}
      ${error && html`<${Problem} error=${error} onRetry=${() => setTurn((n) => n + 1)} />`}
      ${at === 'aim' && html`<${Aim} status=${status} onDone=${(got) => {
        setStatus(got)
        setWant('key')
      }} onCancel=${status.publicKey ? () => setWant('') : null} />`}
      ${at === 'key' && html`<${Key} status=${status} onStart=${start} busy=${busy} onAim=${() => setWant('aim')} />`}
      ${at === 'running' && html`<div><${Steps} setup=${status.setup} />
        <p class="muted">This takes a few minutes, longer on a small VPS. The Cobalt server does it by itself: you can leave this page.</p>
        <div class="row"><${Button} first onPress=${() => act((a) => a.cancelVps())} disabled=${busy}>Stop<//></div></div>`}
      ${at === 'asking' && html`<div>
        <${Notice} title="Is this your VPS?" body="It shows this fingerprint. You are asked only once; from then on nothing else is taken for it.">
          <${Button} first kind="primary" onPress=${() => act((a) => a.trustVps(status.setup.fingerprint))} disabled=${busy}>Yes, it’s mine<//>
          <${Button} onPress=${() => act((a) => a.cancelVps())} disabled=${busy}>Stop<//>
        <//>
        <p><code class="wrap">${status.setup.fingerprint}</code></p>
        <p class="muted">To be sure, compare it with what this says on the VPS. One of its lines should have it.</p>
        <${Copyable} text="for k in /etc/ssh/ssh_host_*_key.pub; do ssh-keygen -lf $k; done" label="Copy the command" />
      </div>`}
      ${at === 'failed' && html`<div>
        <${Notice} tone="bad" title=${failed.title} body=${failed.body}>
          <${Button} first onPress=${start} disabled=${busy}>Try again<//>
          <${Button} onPress=${() => setWant('key')}>Show the key<//>
          ${!status.on && html`<${Button} onPress=${() => setWant('aim')}>Change the VPS<//>`}
          <${Button} kind="danger" disabled=${busy || status.on} onPress=${() => act((a) => a.forgetVps())}>Forget the VPS<//>
        <//>
        <${Steps} setup=${status.setup} />
      </div>`}
      ${(at === 'on' || at === 'off') && html`<${Standing} status=${status} act=${act} busy=${busy} onAgain=${() => setWant('key')} />`}
    </div>
  </div>`
}
