// Saving to SAND: the questions asked before anything is sent. What is
// saved is read by the Cobalt server and sent on by it, so it carries on
// with this page closed.

import { html, useEffect, useRef, useState } from '../view.js'
import { useApp, useSession, useNow, Button, Dialog, Spinner } from '../ui.js'
import { problem } from '../messages.js'
import { clock } from '../timetext.js'
import { bytes, minutes as inWords } from '../sizes.js'

const LENGTHS = [30, 60, 120, 180]
const STEP = 15
const MAX_MINUTES = 12 * 60
/** How many of a plan's files are listed by name. */
const SHOWN = 6

/** Whether there is somewhere to save to: `{ share, busy }`, where `share` is null until known. */
function useShare() {
  const { api } = useApp()
  const [share, setShare] = useState(null)
  useEffect(() => {
    let wanted = true
    api.sand().then((s) => wanted && setShare(s), () => wanted && setShare({ url: '' }))
    return () => {
      wanted = false
    }
  }, [])
  return share
}

/** Said in place of a dialog's questions when no share has been set up. */
function Nowhere({ onClose }) {
  const session = useSession()
  const { deck } = useApp()
  const settings = () => {
    onClose()
    if (deck.full) deck.back()
    session.show('settings')
  }
  return html`<div class="dialog-body">
    <p>Cobalt TV saves films and recordings straight to SAND Harbor's WebDAV share on your network. Give it the share's
      address and password in Settings, then come back.</p>
    <div class="row">
      <${Button} kind="primary" first onPress=${settings}>Open Settings<//>
      <${Button} onPress=${onClose}>Cancel<//>
    </div>
  </div>`
}

/** Asks how long to record `channel` for, then starts. `onAir` is the programme on now, if known. */
export function RecordDialog({ channel, onAir, onClose }) {
  const { api, nav } = useApp()
  const { profile } = useSession()
  const share = useShare()
  const now = useNow(20_000)
  const toEnd = onAir ? Math.ceil((onAir.end - now) / 60_000) : 0
  const offersEnd = toEnd >= 1 && toEnd <= MAX_MINUTES
  const [minutes, setMinutes] = useState(60)
  const [state, setState] = useState({ busy: false, error: null })

  const start = async () => {
    setState({ busy: true, error: null })
    try {
      await api.record(profile.id, channel.id, minutes)
      nav.toast(`Recording ${channel.name} until ${clock(Date.now() + minutes * 60_000)}`)
      onClose()
    } catch (error) {
      setState({ busy: false, error })
    }
  }

  if (!share) return html`<${Dialog} title="Record to SAND" onClose=${onClose}><div class="dialog-body"><${Spinner}>One moment…<//></div><//>`
  if (!share.url) return html`<${Dialog} title="Nowhere to save to yet" onClose=${onClose}><${Nowhere} onClose=${onClose} /><//>`
  const failure = state.error ? problem(state.error) : null
  return html`<${Dialog} title="Record to SAND" onClose=${onClose}>
    <div class="dialog-body">
      <h3>${channel.number ? `${channel.number}  ` : ''}${channel.name}</h3>
      ${onAir && html`<p class="muted clamp">On now: ${onAir.title} · ${clock(onAir.start)}–${clock(onAir.end)}</p>`}
      <p class="muted small label">For how long</p>
      <div class="chips" data-focus-group>
        ${LENGTHS.map((n) => html`<${Button} key=${n} kind="chip" current=${minutes === n} onPress=${() => setMinutes(n)}>${inWords(n)}<//>`)}
        ${offersEnd && html`<${Button} kind="chip" current=${minutes === toEnd && !LENGTHS.includes(toEnd)} onPress=${() => setMinutes(toEnd)}>To the end of the programme<//>`}
      </div>
      <div class="row tight">
        <${Button} onPress=${() => setMinutes(Math.max(STEP, minutes - STEP))} label="Fifteen minutes less">− 15 min<//>
        <span class="record-length"><strong>${inWords(minutes)}</strong><span class="muted small">until ${clock(now + minutes * 60_000)}</span></span>
        <${Button} onPress=${() => setMinutes(Math.min(MAX_MINUTES, minutes + STEP))} label="Fifteen minutes more">+ 15 min<//>
      </div>
      <p class="muted small">Recorded as it is broadcast, straight to Recordings on SAND, with this page closed or the screen on
        something else. A recording is a stream of its own: on an account that allows one at a time, the channel on screen may stop.</p>
      ${failure && html`<p class="field-error">${failure.title}. ${failure.body}</p>`}
      <div class="row">
        <${Button} kind="primary" first onPress=${start} disabled=${state.busy}>● Start recording<//>
        <${Button} onPress=${onClose}>Cancel<//>
      </div>
    </div>
  <//>`
}

/** What a plan has to say for itself, under its figures. */
function planNote(plan) {
  if (plan.error) return `${plan.error} ${plan.files.length ? 'The files found so far can still be saved.' : 'Nothing could be listed.'}`
  if (plan.listing) return 'Looking through the folder…'
  if (!plan.files.length) return 'Nothing here to save.'
  if (plan.measuring) return `Asking the portal how large each file is: ${plan.sized} of ${plan.files.length}. No need to wait.`
  if (plan.truncated) return `Only the first ${plan.files.length} files: a folder this large is best saved a part at a time.`
  if (plan.unknown === plan.files.length) return `The portal does not say how large ${plan.files.length === 1 ? 'it is' : 'they are'}.`
  if (plan.unknown > 0) return `${plan.unknown} more of a size the portal does not give.`
  return 'Every file sized.'
}

/**
 * Counts what saving `what` would send and adds up the sizes, before
 * anything is sent: `{ item, under }` for a title and what it holds, or
 * `{ query, title, under }` for a whole list. *Download* queues it.
 */
export function SaveDialog({ what, onClose }) {
  const { api, nav } = useApp()
  const { profile } = useSession()
  const share = useShare()
  const [plan, setPlan] = useState(null)
  const [state, setState] = useState({ busy: false, error: null })
  const planId = useRef(null)
  const queued = useRef(false)
  const [replace, setReplace] = useState(false)

  useEffect(() => {
    if (!share || !share.url) return undefined
    let wanted = true
    let timer = null
    const look = async () => {
      try {
        const got = await api.plan(planId.current)
        if (!wanted) return
        setPlan(got)
        if (got.listing || got.measuring) timer = setTimeout(look, 700)
      } catch (error) {
        if (wanted) setState({ busy: false, error })
      }
    }
    api.startPlan(profile.id, what).then((started) => {
      planId.current = started.id
      if (wanted) look()
      else api.dropPlan(started.id)
    }, (error) => wanted && setState({ busy: false, error }))
    return () => {
      wanted = false
      clearTimeout(timer)
      if (planId.current && !queued.current) api.dropPlan(planId.current)
    }
  }, [share && share.url])

  const download = async () => {
    setState({ busy: true, error: null })
    try {
      const got = await api.queuePlan(planId.current, { replace })
      queued.current = true
      nav.toast(got.queued === 0 ? 'Already queued to save to SAND'
        : got.queued === 1 ? 'Queued to save to SAND' : `${got.queued} files queued to save to SAND`)
      onClose()
    } catch (error) {
      setState({ busy: false, error })
    }
  }

  const title = what.item ? what.item.name : what.title
  if (!share) return html`<${Dialog} title="Save to SAND" onClose=${onClose}><div class="dialog-body"><${Spinner}>One moment…<//></div><//>`
  if (!share.url) return html`<${Dialog} title="Nowhere to save to yet" onClose=${onClose}><${Nowhere} onClose=${onClose} /><//>`
  const failure = state.error ? problem(state.error) : null
  const files = plan ? plan.files : []
  const total = !plan || plan.listing || !files.length ? '…'
    : plan.bytes === 0 && !plan.measuring ? 'Unknown'
    : `${bytes(plan.bytes)}${plan.measuring || plan.unknown > 0 ? ' +' : ''}`
  return html`<${Dialog} title="Save to SAND" onClose=${onClose} wide>
    <div class="dialog-body">
      <h3 class="clamp">${title}</h3>
      <div class="figures">
        <div><strong>${plan ? `${files.length}${plan.listing ? '…' : ''}` : '…'}</strong><span class="muted small">${files.length === 1 ? 'file' : 'files'}</span></div>
        <div><strong>${total}</strong><span class="muted small">in all</span></div>
      </div>
      ${files.length > 0 && html`<ul class="plan-files">
        ${files.slice(0, SHOWN).map((f) => html`<li key=${f.path}>
          <span class="clamp">${f.title}</span>
          <span class="muted small">${f.sized ? (f.bytes > 0 ? bytes(f.bytes) : 'size unknown') : '…'}</span>
        </li>`)}
        ${files.length > SHOWN && html`<li class="muted small">and ${files.length - SHOWN} more</li>`}
      </ul>`}
      ${plan && html`<p class="muted small">${planNote(plan)}</p>`}
      ${plan && plan.folder && html`<p class="muted small">To <code>${plan.folder}</code></p>`}
      ${!plan && !failure && html`<${Spinner}>Looking…<//>`}
      <p class="muted small">Sent to SAND as it is read, in parts, by the Cobalt server; nothing is kept on this device. It carries on
        with this page closed, and picks up from the last whole part if the network drops.</p>
      <p class="muted small">${replace
        ? 'Every file is sent, and takes the place of one of the same name already on SAND.'
        : 'A file SAND already has, with the same name and size, is skipped.'}</p>
      ${failure && html`<p class="field-error">${failure.title}. ${failure.body}</p>`}
      <div class="row">
        <${Button} kind="primary" first onPress=${download} disabled=${state.busy || !files.length}>
          ${files.length > 1 ? `Download ${files.length} files` : 'Download'}
        <//>
        <${Button} onPress=${onClose}>Cancel<//>
        <${Button} kind="check" role="checkbox" aria-checked=${replace ? 'true' : 'false'}
          onPress=${() => setReplace(!replace)} disabled=${state.busy}>
          <span class="check-box" aria-hidden="true">${replace ? '✓' : ''}</span>Replace existing files
        <//>
      </div>
    </div>
  <//>`
}
