// The clients that go by one VPS: which is the primary, the policies it
// writes to narrow what the others list and find, and what they watched.
// All of it is kept on the VPS; this server is one client of it.

import { html, useEffect, useRef, useState } from '../view.js'
import { useApp, useLoad, Button, Dialog, Header, Notice, Problem, Spinner } from '../ui.js'
import { LIVE, ago, byDay, elsewhere, metrics, narrows, played, primacy, ruleFor, toggled, withRule } from '../control.js'

const when = (iso) => new Date(iso).toLocaleString([], { dateStyle: 'medium', timeStyle: 'short' })

/** Does `run`, noting whether it is under way and what went wrong: `[act, busy, error]`. */
function useAct() {
  const [state, setState] = useState({ busy: false, error: null })
  const alive = useRef(true)
  useEffect(() => () => {
    alive.current = false
  }, [])
  const act = async (run) => {
    setState({ busy: true, error: null })
    try {
      await run()
      if (alive.current) setState({ busy: false, error: null })
      return true
    } catch (error) {
      if (alive.current) setState({ busy: false, error })
      return false
    }
  }
  return [act, state.busy, state.error]
}

/** One client, for the primary to put under a policy, let go straight, or forget. */
function ClientDialog({ client, policies, onClose, onChanged }) {
  const { api } = useApp()
  const [act, busy, error] = useAct()
  const [sure, setSure] = useState(false)
  const change = (what) => act(async () => {
    await api.setClient(client.id, what)
    onChanged()
  })
  return html`<${Dialog} title=${client.name} onClose=${onClose}>
    <div class="dialog-body">
      <dl class="metrics">
        ${metrics(client, Date.now(), (iso) => new Date(iso).toLocaleString([], { dateStyle: 'medium', timeStyle: 'short' })).map(([name, value]) => html`<div key=${name}><dt>${name}</dt><dd>${value}</dd></div>`)}
      </dl>
      <p class="muted small">Last accessed is when it last played something by the VPS. A primary keeps its part for a week from then.</p>
      ${error && html`<${Problem} error=${error} />`}
      <h3>What it lists and finds</h3>
      <div class="row">
        <${Button} first current=${!client.policy} disabled=${busy} onPress=${() => change({ policy: '' })}>Everything<//>
        ${policies.map((p) => html`<${Button} key=${p.id} current=${client.policy === p.id} disabled=${busy} onPress=${() => change({ policy: p.id })}>${p.name}<//>`)}
      </div>
      ${!policies.length && html`<p class="muted small">There are no policies yet. Write one first.</p>`}
      ${!client.primary && html`
        <h3>Without the VPS proxy</h3>
        <p class="muted small">${client.direct
          ? 'It may switch the proxy off and reach the portals straight from where it is.'
          : 'It cannot switch the proxy off: everything it fetches goes by the VPS.'}</p>
        <div class="row">
          <${Button} disabled=${busy} onPress=${() => change({ direct: !client.direct })}>${client.direct ? 'Stop allowing it' : 'Allow it to go straight'}<//>
        </div>
        <h3>Forget it</h3>
        <p class="muted small">It comes back as a new client, under no policy, the next time it is on. What it watched is kept.</p>
        <div class="row">
          ${sure
            ? html`<${Button} kind="danger" disabled=${busy} onPress=${() => act(async () => {
                await api.removeClient(client.id)
                onChanged()
                onClose()
              })}>Yes, forget ${client.name}<//>
              <${Button} onPress=${() => setSure(false)}>Keep it<//>`
            : html`<${Button} kind="danger" disabled=${busy} onPress=${() => setSure(true)}>Forget this client<//>`}
        </div>`}
    </div>
  <//>`
}

/** What the primary sees: the clients, the policies, and the way to what was watched. */
function Primary({ me }) {
  const { api, nav, info } = useApp()
  const clients = useLoad((signal) => api.clients(signal), [])
  const policies = useLoad((signal) => api.policies(signal), [])
  const [open, setOpen] = useState('')
  const titles = Object.fromEntries(info.sections.map((s) => [s.id, s.title]))
  const again = () => {
    clients.reload()
    policies.reload()
  }
  const edit = (policy) => nav.push('policy', { policy, onDone: again })
  const list = clients.data || []
  const kept = policies.data || []
  const chosen = list.find((c) => c.id === open)
  const error = clients.error || policies.error
  return html`
    ${error && html`<${Problem} error=${error} onRetry=${again} />`}
    <section>
      <h2>Clients</h2>
      <p class="muted">Each Android device that goes by this VPS is a client, and so is each Cobalt server, with all its screens.</p>
      ${clients.busy && !clients.data && html`<${Spinner}>Asking the VPS…<//>`}
      <ul class="rows">
        ${list.map((c) => {
          const policy = kept.find((p) => p.id === c.policy)
          return html`<li key=${c.id}>
            <button type="button" class="button row-item" data-focus onClick=${() => setOpen(c.id)}>
              <span class="item-text">
                <strong>${c.name}${c.id === me ? ' (this one)' : ''}</strong>
                <span class="muted small">${[
                  c.primary ? 'Primary' : '',
                  policy ? `Under “${policy.name}”` : 'Lists everything',
                  !c.primary && c.direct ? 'May go straight' : '',
                  `Last accessed ${ago(c.accessed, Date.now())}`,
                ].filter(Boolean).join(' · ')}</span>
              </span>
              <span class="faint">›</span>
            </button>
          </li>`
        })}
      </ul>
    </section>
    <section>
      <h2>Policies</h2>
      <p class="muted">A policy narrows live TV and the library to the categories you pick. It applies to lists and to search, not to
        what is already playing or was left part-way.</p>
      <ul class="rows">
        ${kept.map((p) => html`<li key=${p.id}>
          <button type="button" class="button row-item" data-focus onClick=${() => edit(p)}>
            <span class="item-text"><strong>${p.name}</strong><span class="muted small">${narrows(p, titles)}</span></span>
            <span class="faint">›</span>
          </button>
        </li>`)}
      </ul>
      <div class="row"><${Button} onPress=${() => edit({ name: '', rules: [] })}>New policy<//></div>
    </section>
    <section>
      <h2>What was watched</h2>
      <p class="muted">Every channel, film, episode and programme each client played by this VPS, kept there for a year.</p>
      <div class="row"><${Button} onPress=${() => nav.push('watched', { clients: list })}>See what was watched<//></div>
    </section>
    ${chosen && html`<${ClientDialog} client=${chosen} policies=${kept} onClose=${() => setOpen('')} onChanged=${again} />`}`
}

export function Control() {
  const { api } = useApp()
  const standing = useLoad((signal) => api.standing(signal), [])
  const [act, busy, error] = useAct()
  const [sure, setSure] = useState(false)
  const s = standing.data
  const old = standing.error && standing.error.code === 'NOT_FOUND'
  const at = s && primacy(s, Date.now())
  return html`<div class="page">
    <${Header} title="Clients and restrictions" />
    <div class="column pad scroll settings control">
      ${standing.busy && !s && html`<${Spinner}>Asking the VPS…<//>`}
      ${old && html`<${Notice} title="The Cobalt TV on the VPS is too old for this"
        body="Clients, policies and what was watched are kept there. Open VPS proxy and choose “Upgrade or set up again” to bring it up to date." />`}
      ${standing.error && !old && html`<${Problem} error=${standing.error} onRetry=${standing.reload} />`}
      ${error && html`<${Problem} error=${error} />`}
      ${s && html`
        <${Notice} tone=${s.isPrimary ? 'good' : ''} title=${at.title} body=${at.body}>
          ${at.canClaim && html`<${Button} first kind="primary" disabled=${busy} onPress=${() => act(async () => {
            await api.claimPrimary()
            standing.reload()
          })}>Make this the primary client<//>`}
          ${s.isPrimary && !sure && html`<${Button} disabled=${busy} onPress=${() => setSure(true)}>Give it up<//>`}
          ${s.isPrimary && sure && html`
            <${Button} kind="danger" disabled=${busy} onPress=${() => act(async () => {
              await api.resignPrimary()
              setSure(false)
              standing.reload()
            })}>Yes, give it up<//>
            <${Button} first onPress=${() => setSure(false)}>Stay the primary<//>`}
        <//>
        <section>
          <h2>This client</h2>
          <dl class="facts">
            <dt>Name</dt><dd>${s.client.name}</dd>
            <dt>Lists and search</dt><dd>${s.policy ? `Narrowed by “${s.policy.name}”` : 'Everything'}</dd>
            <dt>Without the proxy</dt><dd>${s.direct ? 'May switch it off' : 'May not switch it off'}</dd>
          </dl>
        </section>
        ${s.isPrimary && html`<${Primary} me=${s.client.id} />`}`}
    </div>
  </div>`
}

/** One section of one portal, in a policy: as the portal has it, or only the categories ticked. */
function SectionRule({ portal, section, title, policy, onChange }) {
  const { api } = useApp()
  const rule = ruleFor(policy, portal.key, section)
  const [open, setOpen] = useState(false)
  const fetched = useLoad(async (signal) => {
    if (!rule && !open) return null
    const list = section === LIVE ? await api.allGenres(portal.id, signal) : await api.allCategories(portal.id, section, signal)
    return list.filter((c) => c.id !== '*')
  }, [portal.id, section, !!rule || open])
  const set = (categories) => onChange(withRule(policy, portal.key, portal.name, section, categories))
  const known = fetched.data || []
  // What was ticked and is no longer one of the portal's is shown still, to be unticked.
  const gone = rule ? rule.categories.filter((c) => fetched.data && !known.some((k) => k.id === c.id)) : []
  return html`<div class="rule">
    <div class="rule-head">
      <strong>${title}</strong>
      <span class="muted small">${rule ? (rule.categories.length ? `Only ${rule.categories.length} of its categories` : 'Nothing of it is listed') : 'Everything'}</span>
    </div>
    <div class="row">
      <${Button} current=${!rule} onPress=${() => {
        setOpen(false)
        set(null)
      }}>Everything<//>
      <${Button} current=${!!rule} onPress=${() => {
        setOpen(true)
        if (!rule) set([])
      }}>Only some categories<//>
    </div>
    ${rule && fetched.busy && !fetched.data && html`<${Spinner}>Fetching its categories…<//>`}
    ${rule && fetched.error && html`<${Problem} error=${fetched.error} onRetry=${fetched.reload} />`}
    ${rule && fetched.data && html`<ul class="ticks">
      ${[...known, ...gone].map((c) => {
        const ticked = rule.categories.some((r) => r.id === c.id)
        return html`<li key=${c.id}>
          <button type="button" class="button tick" data-focus role="checkbox" aria-checked=${ticked ? 'true' : 'false'}
            onClick=${() => set(toggled(rule.categories, c))}>
            <span class="tick-mark" aria-hidden="true">${ticked ? '✓' : ''}</span>
            <span class="grow clamp">${c.title || c.id}</span>
          </button>
        </li>`
      })}
    </ul>`}
    ${rule && fetched.data && !known.length && !gone.length && html`<p class="muted small">This portal has no categories here.</p>`}
  </div>`
}

/** A policy: its name, and for each portal of this server, what is left of each section. */
export function PolicyEditor({ policy: given, onDone }) {
  const { api, nav, info } = useApp()
  const [policy, setPolicy] = useState(given)
  const portals = useLoad((signal) => api.vpsPortals(signal), [])
  const [at, setAt] = useState('')
  const [act, busy, error] = useAct()
  const [sure, setSure] = useState(false)
  const list = portals.data || []
  const portal = list.find((p) => p.id === at) || list[0]
  const sections = [{ id: LIVE, title: 'Live TV' }, ...info.sections.filter((s) => s.hasCategories && !s.live)]
  const others = elsewhere(policy, list.map((p) => p.key))
  const titles = Object.fromEntries(sections.map((s) => [s.id, s.title]))
  const done = () => {
    if (onDone) onDone()
    nav.back()
  }
  const save = (event) => {
    event.preventDefault()
    act(async () => {
      await api.savePolicy(policy)
      done()
    })
  }
  return html`<div class="page">
    <${Header} title=${given.id ? 'Policy' : 'New policy'} under="What a client under it lists and finds" />
    <form class="column pad scroll control" onSubmit=${save} novalidate>
      <label class="field">
        <span>Name</span>
        <input type="text" name="policy-name" data-focus="first" autocomplete="off" maxlength="80" placeholder="Children"
          value=${policy.name} onInput=${(e) => setPolicy({ ...policy, name: e.target.value })} />
        <span class="field-hint">What you will pick it by</span>
      </label>
      ${portals.busy && !portals.data && html`<${Spinner}>Looking…<//>`}
      ${portals.error && html`<${Problem} error=${portals.error} onRetry=${portals.reload} />`}
      ${portals.data && !list.length && html`<p class="muted">There are no portals set up on this server to pick categories from.</p>`}
      ${list.length > 1 && html`<div class="chips">
        ${list.map((p) => html`<${Button} key=${p.id} kind="chip" current=${portal && p.id === portal.id} onPress=${() => setAt(p.id)}>${p.name}<//>`)}
      </div>`}
      ${portal && html`<section key=${portal.id}>
        <h2>${portal.name}</h2>
        <p class="muted small">A section left at “Everything” is as the portal has it. A client that uses this portal by another MAC
          address is under the same rules.</p>
        ${sections.map((s) => html`<${SectionRule} key=${`${portal.id}:${s.id}`} portal=${portal} section=${s.id} title=${s.title}
          policy=${policy} onChange=${setPolicy} />`)}
      </section>`}
      ${others.length > 0 && html`<section>
        <h2>Portals that are not on this server</h2>
        <ul class="rows">
          ${others.map((r) => html`<li key=${`${r.portal}:${r.section}`} class="cat-row">
            <span class="grow"><strong>${r.portalName || r.portal}</strong>
              <span class="muted small"> · ${narrows({ rules: [r] }, titles)}</span></span>
            <${Button} kind="quiet" onPress=${() => setPolicy(withRule(policy, r.portal, r.portalName, r.section, null))}>Lift<//>
          </li>`)}
        </ul>
      </section>`}
      ${error && html`<${Problem} error=${error} />`}
      <div class="row">
        <button type="submit" class="button primary" data-focus disabled=${busy}>${busy ? 'Saving…' : 'Save'}</button>
        <${Button} onPress=${nav.back}>Cancel<//>
        ${given.id && !sure && html`<${Button} kind="danger" disabled=${busy} onPress=${() => setSure(true)}>Delete this policy<//>`}
        ${given.id && sure && html`<${Button} kind="danger" disabled=${busy} onPress=${() => act(async () => {
          await api.deletePolicy(given.id)
          done()
        })}>Yes, delete it<//>`}
      </div>
      ${sure && html`<p class="muted small">The clients under it will list everything again.</p>`}
    </form>
  </div>`
}

/** What was watched, newest first, a page at a time. */
export function Watched({ clients = [] }) {
  const { api } = useApp()
  const [client, setClient] = useState('')
  const [pages, setPages] = useState({ entries: [], next: 0, busy: true, error: null })
  const turn = useRef(0)
  const load = async (before, had) => {
    const mine = ++turn.current
    setPages((p) => ({ ...p, busy: true, error: null }))
    try {
      const got = await api.watched({ client, before })
      if (mine === turn.current) setPages({ entries: [...had, ...got.entries], next: got.next, busy: false, error: null })
    } catch (error) {
      if (mine === turn.current) setPages((p) => ({ ...p, busy: false, error }))
    }
  }
  useEffect(() => {
    setPages({ entries: [], next: 0, busy: true, error: null })
    load(0, [])
  }, [client])
  const day = (iso) => new Date(iso).toLocaleDateString([], { weekday: 'long', day: 'numeric', month: 'long', year: 'numeric' })
  const time = (iso) => new Date(iso).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })
  const rows = byDay(pages.entries, day)
  return html`<div class="page">
    <${Header} title="What was watched" under="By this VPS, over the last year" />
    <div class="column pad scroll control">
      <div class="chips">
        <${Button} first kind="chip" current=${client === ''} onPress=${() => setClient('')}>Everyone<//>
        ${clients.map((c) => html`<${Button} key=${c.id} kind="chip" current=${client === c.id} onPress=${() => setClient(c.id)}>${c.name}<//>`)}
      </div>
      <ul class="watched">
        ${rows.map((r) => {
          if (r.day) return html`<li key=${`d:${r.day}`} class="watched-day"><h2>${r.day}</h2></li>`
          const e = r.entry
          const text = played(e)
          return html`<li key=${e.seq} class="watched-row" title=${when(e.at)}>
            <span class="watched-time">${time(e.at)}</span>
            <span class="item-text"><strong>${text.title}</strong><span class="muted small">${text.under}</span></span>
            ${client === '' && html`<span class="muted small watched-who">${e.clientName || 'A client that is gone'}</span>`}
          </li>`
        })}
      </ul>
      ${pages.busy && html`<${Spinner}>Asking the VPS…<//>`}
      ${pages.error && html`<${Problem} error=${pages.error} onRetry=${() => load(pages.entries.length ? pages.next : 0, pages.entries)} />`}
      ${!pages.busy && !pages.error && !pages.entries.length && html`<p class="empty">Nothing has been watched by this VPS yet.</p>`}
      ${!pages.busy && pages.next > 0 && html`<div class="row"><${Button} onPress=${() => load(pages.next, pages.entries)}>Show older<//></div>`}
      ${!pages.busy && !pages.next && pages.entries.length > 0 && html`<p class="muted small">That is all of it.</p>`}
    </div>
  </div>`
}
