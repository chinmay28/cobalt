// The guide, two ways: every channel of the list against the next three
// hours, as a grid; or one channel's day, with what has been kept of it to
// watch again.

import { html, useEffect, useMemo, useRef, useState } from '../view.js'
import { useApp, useSession, useLoad, useNow, useStretch, useNarrow, usePrefs, useActions, held, Sentinel, Button, Problem, Spinner } from '../ui.js'
import { Action } from '../keys.js'
import { clock, dayOf, guideDays } from '../timetext.js'
import { GridWindow } from '../guidegrid.js'
import { useProgrammes, channelsOf } from './live.js'

/** How many days back the guide offers at most, however long the portal keeps things. */
const MAX_DAYS_BACK = 7

export function Guide({ channelId: asked, active }) {
  const session = useSession()
  const { live, recent } = session
  const narrow = useNarrow()
  const prefs = usePrefs()
  const channels = (live.data && live.data.channels) || []
  const [channelId, setChannelId] = useState(asked || recent[0] || null)
  // Sent here for one channel: its day is what was asked for.
  const [forced, setForced] = useState(asked ? 'day' : null)
  useEffect(() => {
    if (asked) {
      setChannelId(asked)
      setForced('day')
    }
  }, [asked])

  const view = forced || prefs.view('guide') || (narrow ? 'day' : 'grid')
  const choose = (v) => {
    setForced(null)
    prefs.setView('guide', v)
  }
  useActions(active, ({ action }) => {
    if (action !== Action.GUIDE) return false
    choose(view === 'grid' ? 'day' : 'grid')
    return true
  })

  if (!live.data) {
    return live.error
      ? html`<div class="pad"><${Problem} error=${live.error} onRetry=${live.reload} /></div>`
      : html`<div class="pad"><${Spinner}>Fetching channels…<//></div>`
  }
  if (!channels.length) return html`<p class="empty pad">This portal has no channels to show a guide for.</p>`

  const switcher = html`<div class="chips views" aria-label="View" data-focus-group>
    <${Button} kind="chip" current=${view === 'grid'} onPress=${() => choose('grid')}>All channels<//>
    <${Button} kind="chip" current=${view === 'day'} onPress=${() => choose('day')}>One channel<//>
  </div>`
  const oneDay = (id) => {
    setChannelId(id)
    setForced('day')
  }
  return view === 'grid'
    ? html`<${Grid} switcher=${switcher} onDay=${oneDay} active=${active} />`
    : html`<${Day} switcher=${switcher} channelId=${channelId} onChannel=${setChannelId} />`
}

/** Every channel of the list live TV is on, against the clock. */
function Grid({ switcher, onDay, active }) {
  const { nav, prefs } = useApp()
  const session = useSession()
  const { profile, live, favourites, recent, group } = session
  const now = useNow(20_000)
  const all = live.data.channels
  const hidden = prefs.categories(profile.id, 'itv').hidden
  const listed = useMemo(() => {
    const of = channelsOf(group, all, favourites, recent, hidden)
    return of.length ? of : all
  }, [group, all, favourites, recent, hidden.join()])
  const { nowOn, want } = useProgrammes(profile.id)
  const window_ = useMemo(() => GridWindow.at(now), [Math.floor(now / (30 * 60_000))])
  const [shown, more, reach] = useStretch(listed.length, group, 40)

  const pick = (channel, p) => {
    if (p.start <= now && now < p.end) return session.playChannel(channel, listed)
    return nav.toast(p.start > now ? `On at ${clock(p.start)}` : 'That one has ended')
  }
  const onFocusIn = (event) => {
    const row = event.target.closest('[data-index]')
    if (!row) return
    want(row.dataset.channel)
    reach(Number(row.dataset.index))
  }
  const rows = useRef(null)
  useEffect(() => {
    if (active && rows.current && !rows.current.contains(document.activeElement)) {
      const first = rows.current.querySelector('.cell.now') || rows.current.querySelector('[data-focus]')
      if (first && document.body.classList.contains('keys')) first.focus({ preventScroll: true })
    }
  }, [active])

  const nowAt = window_.fraction(now)
  return html`<div class="column framed guide-grid">
    <header class="bar-top">
      <h1>Guide</h1>
      ${switcher}
      <span class="grow"></span>
      <span class="clock">${clock(now)}</span>
    </header>
    <div class="grid-head" aria-hidden="true">
      <span class="grid-channel"></span>
      <div class="grid-ticks">${window_.ticks().map((t) => html`<span key=${t}>${clock(t)}</span>`)}</div>
    </div>
    <div class="scroll" ref=${rows} onFocusIn=${onFocusIn}>
      ${listed.slice(0, shown).map((c, index) => html`<div class="grid-row" key=${c.id} data-index=${index} data-channel=${c.id}>
        <button type="button" class="button grid-channel" data-focus onClick=${() => session.playChannel(c, listed)} ...${held(() => onDay(c.id))}>
          <span class="channel-number">${c.number || ''}</span><span class="clamp one">${c.name}</span>
        </button>
        <div class="grid-cells">
          ${window_.cells(nowOn(c.id)).map((cell) => {
            const width = { flex: `${(cell.end - cell.start) / window_.length} 0 0` }
            if (!cell.programme) return html`<span class="cell none" key=${cell.start} style=${width}></span>`
            const on = cell.start <= now && now < cell.end
            const done = on ? Math.round(((now - cell.start) / (cell.end - cell.start)) * 100) : 0
            return html`<button type="button" key=${cell.start} class=${`button cell ${on ? 'now' : ''}`} data-focus style=${on ? { ...width, '--done': `${done}%` } : width}
              onClick=${() => pick(c, cell.programme)} ...${held(() => onDay(c.id))}>
              <span class="clamp one">${cell.programme.title}</span>
            </button>`
          })}
          <span class="grid-now" style=${{ left: `${nowAt * 100}%` }}></span>
        </div>
      </div>`)}
      ${shown < listed.length && html`<${Sentinel} onSeen=${more} />`}
    </div>
    <footer class="keys-hint">OK watch what is on now · hold OK that channel’s whole day · G one channel</footer>
  </div>`
}

/** One channel's day. */
function Day({ switcher, channelId, onChannel }) {
  const { api, nav, deck } = useApp()
  const session = useSession()
  const { profile, live } = session
  const channels = live.data.channels
  const now = useNow()
  const [date, setDate] = useState(() => dayOf(Date.now()))

  const channel = channels.find((c) => c.id === channelId) || channels[0]
  const days = useMemo(() => guideDays(now, Math.min(MAX_DAYS_BACK, channel.catchupDays || 0)), [dayOf(now), channel.catchupDays])
  const day = useLoad((signal) => api.epgDay(profile.id, channel.id, date, signal), [profile.id, channel.id, date])
  const [shown, more, reach] = useStretch(channels.length, 'guide')

  // A day, once fetched, opens at what is on now.
  const list = useRef(null)
  useEffect(() => {
    const on = list.current && list.current.querySelector('.programme.now')
    if (on) on.scrollIntoView({ block: 'center' })
  }, [day.data])
  // The channel chosen stays in sight among the others.
  const side = useRef(null)
  useEffect(() => {
    const at = channels.findIndex((c) => c.id === channel.id)
    if (at >= 0) reach(at)
    const el = side.current && side.current.querySelector('[aria-current="true"]')
    if (el) el.scrollIntoView({ block: 'nearest', inline: 'center' })
  }, [channel.id])

  const again = (p) => deck.play({ play: { catchup: p, channel } })
  const kept = (p) => !!(p.archived && p.id)
  const choose = (p) => {
    if (p.start <= now && now < p.end) return session.playChannel(channel, channels)
    if (p.end <= now && kept(p)) return again(p)
    return nav.toast(p.start > now ? `On at ${clock(p.start)}` : 'The portal did not keep this one')
  }
  // Held, the one on now starts from its beginning, where the portal keeps it.
  const fromStart = (p) => {
    if (kept(p)) again(p)
    else nav.toast('The portal does not keep this channel’s programmes')
  }

  const programmes = day.data || []
  return html`<div class="split">
    <aside class="groups wide" ref=${side} aria-label="Channels" data-focus-group onFocusIn=${(e) => {
      const el = e.target.closest('[data-index]')
      if (el) reach(Number(el.dataset.index))
    }}>
      ${channels.slice(0, shown).map((c, index) => html`<${Button} key=${c.id} kind="group" current=${c.id === channel.id}
        data-index=${index} onPress=${() => onChannel(c.id)}>
        <span class="channel-number">${c.number || ''}</span> ${c.name}
      <//>`)}
      ${shown < channels.length && html`<${Sentinel} onSeen=${more} />`}
    </aside>
    <div class="column framed">
      <header class="bar-top">
        <h1>${channel.name}</h1>
        ${switcher}
        <span class="grow"></span>
        <span class="clock">${clock(now)}</span>
      </header>
      <div class="chips" aria-label="Day" data-focus-group>
        ${days.map((d) => html`<${Button} key=${d.date} kind="chip" current=${d.date === date} onPress=${() => setDate(d.date)}>${d.label}<//>`)}
      </div>
      <div class="scroll">
      ${day.busy && !day.data && html`<${Spinner}>Fetching the guide…<//>`}
      ${day.error && html`<${Problem} error=${day.error} onRetry=${day.reload} />`}
      ${day.data && programmes.length === 0 && html`<p class="empty">The portal has no guide for this channel on this day.</p>`}
      <ul class="programmes" ref=${list}>
        ${programmes.map((p, index) => {
          const on = p.start <= now && now < p.end
          const past = p.end <= now
          return html`<li key=${`${p.start}-${index}`}>
            <button type="button" class=${`button programme ${on ? 'now' : ''} ${past ? 'past' : ''}`} data-focus=${on ? 'first' : ''}
              onClick=${() => choose(p)} ...${held(on ? () => fromStart(p) : undefined)}>
              <span class="programme-time">${clock(p.start)}</span>
              <span class="programme-text">
                <strong>${p.title}</strong>
                ${p.description && html`<span class="muted clamp">${p.description}</span>`}
              </span>
              ${on && html`<span class="tag live">On now</span>`}
              ${past && kept(p) && html`<span class="tag">⟲ Watch again</span>`}
            </button>
          </li>`
        })}
      </ul>
      </div>
      <footer class="keys-hint">OK watch · on one that has ended, watch it again · hold OK on the one on now to start it from the beginning</footer>
    </div>
  </div>`
}
