// Diagnostics: everything the server said to portals and heard back, newest
// first, to read on the screen when something fails.

import { html } from '../view.js'
import { useApp, useLoad, Button, Header, Spinner, Problem } from '../ui.js'

const time = (iso) => {
  const d = new Date(iso)
  const two = (n) => String(n).padStart(2, '0')
  return `${two(d.getHours())}:${two(d.getMinutes())}:${two(d.getSeconds())}`
}

const pathOf = (url) => url.split('?')[0]

export function Diagnostics() {
  const { api } = useApp()
  const { data, error, busy, reload } = useLoad((signal) => api.diagnostics(signal), [])
  const clear = async () => {
    await api.clearDiagnostics().catch(() => {})
    reload()
  }
  const entries = data ? [...data.entries].reverse() : []
  let zone = ''
  try {
    zone = Intl.DateTimeFormat().resolvedOptions().timeZone
  } catch {
    // Left out.
  }
  return html`<div class="page">
    <${Header} title="Diagnostics" under=${data ? `Cobalt TV ${data.version} · server ${data.system} · ${zone}` : ''}>
      <span class="grow"></span>
      <${Button} kind="quiet" onPress=${reload} disabled=${busy}>Refresh<//>
      <${Button} kind="quiet" onPress=${clear}>Clear<//>
    <//>
    <div class="column pad">
      ${!data && busy && html`<${Spinner}>Fetching…<//>`}
      ${error && !data && html`<${Problem} error=${error} onRetry=${reload} />`}
      ${data && entries.length === 0 && html`<p class="empty">Nothing yet. Open a portal, then come back here.</p>`}
      <ul class="diag">
        ${entries.map((e, index) => html`<li key=${`${e.at}-${index}`}>
          <button type="button" class="button diag-entry" data-focus=${index === 0 ? 'first' : ''}>
            <span class="diag-head">
              <code class="muted">${time(e.at)}</code>
              <strong>${e.note ? e.note : e.action || pathOf(e.url)}</strong>
              ${!e.note && html`<code class=${e.failure || e.status >= 400 ? 'bad' : 'muted'}>${e.failure ? 'no answer' : `HTTP ${e.status}`} · ${e.millis} ms</code>`}
            </span>
            ${!e.note && html`<span class="diag-body">
              <span class="muted small">Request</span>
              <code>GET ${pathOf(e.url)}</code>
              ${(e.query || []).map((q) => html`<code key=${q.name}>  ${q.name} = ${q.value}</code>`)}
              ${Object.entries(e.headers || {}).map(([name, value]) => html`<code key=${name}>  ${name}: ${value}</code>`)}
              <span class="muted small">${e.failure ? 'Failure' : `Answer (${e.bodyLength} bytes)`}</span>
              <code class="wrap">${e.failure || e.body || '(empty)'}</code>
            </span>`}
          </button>
        </li>`)}
      </ul>
    </div>
  </div>`
}
