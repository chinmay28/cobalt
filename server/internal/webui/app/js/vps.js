// Going by a VPS: what to show for how it stands, and what to copy.

/**
 * What the screen is for just now, by the server's answer (Api.vps):
 *
 *   'aim'      ask which machine
 *   'key'      show the key to add
 *   'running'  setup is under way
 *   'asking'   is this your machine?
 *   'failed'   setup stopped
 *   'on'       everything goes by the VPS
 *   'off'      it is set up, and switched off
 *
 * `want` is what the person asked for instead, 'aim' or 'key', which gives
 * way to a setup that is under way.
 */
export function stage(status, want = '') {
  const phase = status.setup ? status.setup.phase : ''
  if (phase === 'running' || phase === 'asking') return phase
  if (want) return want
  if (phase === 'failed') return 'failed'
  if (status.on) return 'on'
  if (status.ready) return 'off'
  return status.publicKey ? 'key' : 'aim'
}

/** How the proxy stands, in a line, for the settings. */
export function summary(status) {
  switch (stage(status)) {
    case 'running':
    case 'asking':
      return `Setting up\u2026 ${status.setup.percent}%`
    case 'failed':
      return status.on ? 'On. The last setup did not finish.' : 'Setup did not finish.'
    case 'on':
      return status.tunnel && status.tunnel.up
        ? `On. Everything for your portals goes by ${status.target.host}.`
        : 'On, but the tunnel is down. Nothing plays until it is back; nothing goes round it.'
    case 'off':
      return 'Set up, and switched off. Your portals are reached straight from home.'
    default:
      return ''
  }
}

/** The command that adds `key` to authorized_keys, to paste into the VPS's shell. */
export function addCommand(key) {
  return `mkdir -p ~/.ssh && chmod 700 ~/.ssh && echo '${key}' >> ~/.ssh/authorized_keys && chmod 600 ~/.ssh/authorized_keys`
}

/** What the target's draft is as the server takes it: the port a number, 0 for one that is none. */
export function target(draft) {
  const port = draft.port.trim()
  return { host: draft.host.trim(), user: draft.user.trim(), port: port === '' ? 0 : /^\d+$/.test(port) ? Number(port) : -1 }
}

/**
 * Which way connections went (the diagnostics' `route`), in words:
 * `{ tone, title, body }`. `good` only when it can be said that nothing went
 * straight out.
 */
export function verdict(route, tunnel) {
  if (!route) return null
  const n = (count, one) => `${count} ${one}${count === 1 ? '' : 's'}`
  if (!route.viaVps) {
    return { tone: '', title: 'Straight from home', body: `${n(route.direct, 'connection')} made straight to your portals and their servers. No VPS is in use.` }
  }
  if (route.direct > 0) {
    return { tone: 'bad', title: 'Some connections went straight out', body: `${n(route.direct, 'connection')} did not go by the VPS. This should not happen.` }
  }
  const up = tunnel && tunnel.up
  // A portal on one's own network is reached there, VPS or no: said, so that nothing is unaccounted for.
  const home = route.home > 0 ? ` On your own network: ${route.home}.` : ''
  return {
    tone: up ? 'good' : 'warn',
    title: up ? 'Everything goes by the VPS' : 'The tunnel is down',
    body: `By the VPS: ${route.vps}. Straight from home: 0.${home}${up ? '' : ' Nothing plays until the tunnel is back; it is being tried again.'}`,
  }
}

/**
 * Puts text on the clipboard; false when the browser will not. A page over
 * plain http has no navigator.clipboard, on an iPhone as anywhere, so then
 * the text is selected in a field and copied the old way, which must happen
 * within the tap that asked for it.
 */
export async function copy(text, page = globalThis) {
  const { navigator, document, isSecureContext } = page
  if (isSecureContext && navigator && navigator.clipboard) {
    try {
      await navigator.clipboard.writeText(text)
      return true
    } catch {
      // Not allowed: the old way.
    }
  }
  const field = document.createElement('textarea')
  field.value = text
  field.readOnly = true
  field.className = 'copy-field'
  const was = document.activeElement
  document.body.append(field)
  field.focus()
  field.setSelectionRange(0, text.length)
  let done = false
  try {
    done = document.execCommand('copy')
  } catch {
    done = false
  }
  field.remove()
  if (was && was.focus) was.focus()
  return done
}
