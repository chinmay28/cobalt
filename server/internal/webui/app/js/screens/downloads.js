// Downloads: what is being saved to SAND, what is waiting, and what is done.

import { html, useEffect, useState } from '../view.js'
import { useApp, useNow, Button, Header, Bar } from '../ui.js'
import { problem } from '../messages.js'
import { isActive, forAll, summary, progressLine } from '../sizes.js'

/**
 * What is being saved, asked for again every `everyMs` while `on`: `{ jobs,
 * share, error, reload }`. `jobs` is null until the first answer.
 */
export function useTransfers(on, everyMs = 2000) {
  const { api } = useApp()
  const [state, setState] = useState({ jobs: null, share: true, error: null })
  const [turn, setTurn] = useState(0)
  useEffect(() => {
    if (!on) return undefined
    let wanted = true
    const ask = () => api.transfers().then(
      (got) => wanted && setState({ jobs: got.jobs, share: got.share, error: null }),
      (error) => wanted && setState((s) => ({ ...s, error })),
    )
    ask()
    const timer = setInterval(() => {
      if (!document.hidden) ask()
    }, everyMs)
    return () => {
      wanted = false
      clearInterval(timer)
    }
  }, [on, everyMs, turn])
  return { ...state, reload: () => setTurn((t) => t + 1) }
}

const mark = (job) => (job.state === 'done' ? '✓' : job.state === 'failed' ? '!' : job.state === 'paused' ? '‖' : job.kind === 'live' ? '●' : '↓')
/** Waiting, under way or paused: there is still something to cancel. */
const isOpen = (job) => isActive(job) || job.state === 'paused'

export function Downloads({ active }) {
  const { api, nav } = useApp()
  const { jobs, share, error, reload } = useTransfers(active)
  const now = useNow(5000)
  const act = async (what) => {
    try {
      await what()
    } catch (failure) {
      nav.toast(problem(failure).title)
    }
    reload()
  }
  const list = jobs ? [...jobs].reverse() : []
  // What Clear finished takes off: all that is over, but for what failed and may be tried again.
  const finished = list.filter((j) => !isOpen(j) && !(j.state === 'failed' && j.retryable)).length
  const all = forAll(list)
  const touch = matchMedia('(pointer: coarse)').matches

  return html`<div class="page">
    <${Header} title="Downloads" under=${jobs ? (share ? summary(jobs) : 'Nowhere to save to yet: set SAND’s share in Settings.') : ''}>
      <span class="grow"></span>
      ${all.pause && html`<${Button} kind="quiet" onPress=${() => act(() => api.allTransfers('pause'))}>Pause all<//>`}
      ${all.resume && html`<${Button} kind="quiet" onPress=${() => act(() => api.allTransfers('resume'))}>Resume all<//>`}
      ${all.cancel && html`<${Button} kind="quiet" onPress=${() => act(() => api.allTransfers('cancel'))}>Cancel all<//>`}
      ${finished > 0 && html`<${Button} kind="quiet" onPress=${() => act(() => api.clearTransfers())}>Clear finished<//>`}
    <//>
    <div class="column pad">
      ${error && !jobs && html`<p class="empty">${problem(error).title}. ${problem(error).body}</p>`}
      ${jobs && list.length === 0 && html`<div class="empty">
        <h2>Nothing saved yet</h2>
        <p>${touch
          ? 'Press and hold a film, a series or a season in the Video club to save it to SAND, or tap Download all for the whole list. Tap ● Record while watching a channel to record it.'
          : 'Hold OK on a film, a series or a season in the Video club to save it to SAND, or choose Download all for the whole list. Hold OK while watching a channel to record it.'}</p>
      </div>`}
      <ul class="jobs">
        ${list.map((job, index) => html`<li class=${`job ${job.state}`} key=${job.id}>
          <span class="job-mark" aria-hidden="true">${mark(job)}</span>
          <div class="job-text">
            <strong class="clamp">${job.title}</strong>
            <span class="muted small path">${job.kind === 'live' ? 'Recording · ' : ''}${job.path}</span>
            ${job.state === 'running' && job.total > 0 && html`<${Bar} value=${job.bytes / job.total} />`}
            <span class=${`small ${job.state === 'failed' ? 'bad' : 'muted'}`}>${progressLine(job, now)}</span>
          </div>
          <div class="job-buttons">
            ${isActive(job) && job.kind === 'live' && job.state === 'running' && html`<${Button} first=${index === 0} onPress=${() => act(() => api.transferAction(job.id, 'stop'))}>Stop and keep<//>`}
            ${isOpen(job) && html`<${Button} kind="quiet" first=${index === 0 && !(job.kind === 'live' && job.state === 'running')} onPress=${() => act(() => api.transferAction(job.id, 'cancel'))}>Cancel<//>`}
            ${!isOpen(job) && job.state !== 'done' && job.kind === 'file' && job.retryable && html`<${Button} first=${index === 0} onPress=${() => act(() => api.transferAction(job.id, 'retry'))}>Try again<//>`}
            ${!isOpen(job) && html`<${Button} kind="quiet" onPress=${() => act(() => api.removeTransfer(job.id))}>Remove<//>`}
          </div>
        </li>`)}
      </ul>
    </div>
  </div>`
}
