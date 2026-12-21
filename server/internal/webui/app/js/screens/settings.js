// Settings: which portal this is and what it says of the account, and the few
// things there are to change.

import { html } from '../view.js'
import { useApp, useSession, Button, Notice } from '../ui.js'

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
  const standalone = matchMedia('(display-mode: standalone), (display-mode: fullscreen)').matches

  return html`<div class="column pad settings">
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
    <section>
      <h2>This screen</h2>
      <p class="muted">
        ${standalone
          ? 'Running as an installed app.'
          : 'In a browser. Where the browser offers “Install” or “Add to Home Screen”, Cobalt TV opens as an app of its own, full screen. Most browsers offer that only over https or on the machine the server runs on.'}
      </p>
      <p class="muted">
        Favourites are kept by the portal; what was watched lately and where films were left are kept by this browser.
      </p>
    </section>
    <section>
      <h2>Cobalt TV</h2>
      <p class="muted">Server ${info.version}${info.demo ? ' · demo portal on' : ''}</p>
      ${info.password && html`<div class="row"><${Button} onPress=${signOut}>Sign out<//></div>`}
    </section>
  </div>`
}
