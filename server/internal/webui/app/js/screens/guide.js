// The guide: one channel's day, with what has been kept of it to watch again.

import { html, useEffect, useMemo, useRef, useState } from '../view.js'
import { useApp, useSession, useLoad, useNow, useStretch, Sentinel, Button, Problem, Spinner } from '../ui.js'
import { clock, dayOf, guideDays } from '../timetext.js'

/** How many days back the guide offers at most, however long the portal keeps things. */
const MAX_DAYS_BACK = 7

export function Guide({ channelId: asked }) {
  const { api, nav } = useApp()
  const session = useSession()
  const { profile, live, recent } = session
  const channels = (live.data && live.data.channels) || []
  const now = useNow()
  const [channelId, setChannelId] = useState(asked || recent[0] || null)
  const [date, setDate] = useState(() => dayOf(Date.now()))
  useEffect(() => {
    if (asked) setChannelId(asked)
  }, [asked])

  const channel = channels.find((c) => c.id === channelId) || channels[0]
  const days = useMemo(() => guideDays(now, Math.min(MAX_DAYS_BACK, (channel && channel.catchupDays) || 0)), [dayOf(now), channel && channel.catchupDays])
  const day = useLoad(
    (signal) => (channel ? api.epgDay(profile.id, channel.id, date, signal) : Promise.resolve([])),
    [profile.id, channel && channel.id, date],
  )
  const [shown, more, reach] = useStretch(channels.length, 'guide')

  // A day, once fetched, opens at what is on now.
  const list = useRef(null)
  useEffect(() => {
    const on = list.current && list.current.querySelector('.programme.now')
    if (on) on.scrollIntoView({ block: 'center' })
  }, [day.data])

  const choose = (p) => {
    if (p.start <= now && now < p.end) return session.playChannel(channel, channels)
    if (p.end <= now && p.archived && p.id) return nav.push('player', { play: { catchup: p, channel } })
    return nav.toast(p.start > now ? `On at ${clock(p.start)}` : 'The portal did not keep this one')
  }

  if (!live.data) {
    return live.error
      ? html`<div class="pad"><${Problem} error=${live.error} onRetry=${live.reload} /></div>`
      : html`<div class="pad"><${Spinner}>Fetching channels…<//></div>`
  }
  if (!channel) return html`<p class="empty">This portal has no channels to show a guide for.</p>`

  const programmes = day.data || []
  return html`<div class="split">
    <aside class="groups wide" aria-label="Channels" data-focus-group onFocusIn=${(e) => {
      const el = e.target.closest('[data-index]')
      if (el) reach(Number(el.dataset.index))
    }}>
      ${channels.slice(0, shown).map((c, index) => html`<${Button} key=${c.id} kind="group" current=${c.id === channel.id}
        data-index=${index} onPress=${() => setChannelId(c.id)}>
        <span class="channel-number">${c.number || ''}</span> ${c.name}
      <//>`)}
      ${shown < channels.length && html`<${Sentinel} onSeen=${more} />`}
    </aside>
    <div class="column framed">
      <header class="bar-top">
        <h1>${channel.name}</h1>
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
          const kept = p.end <= now && p.archived && p.id
          return html`<li key=${`${p.start}-${index}`}>
            <button type="button" class=${`button programme ${on ? 'now' : ''} ${p.end <= now ? 'past' : ''}`} data-focus=${on ? 'first' : ''} onClick=${() => choose(p)}>
              <span class="programme-time">${clock(p.start)}</span>
              <span class="programme-text">
                <strong>${p.title}</strong>
                ${p.description && html`<span class="muted clamp">${p.description}</span>`}
              </span>
              ${on && html`<span class="tag live">On now</span>`}
              ${kept && html`<span class="tag">▶ Watch again</span>`}
            </button>
          </li>`
        })}
      </ul>
      </div>
    </div>
  </div>`
}
