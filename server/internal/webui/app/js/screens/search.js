// Search: channels by name, from the list in hand, and the portal's films and
// series by whatever the portal matches them on.

import { html, useState } from '../view.js'
import { useApp, useSession, useLoad, Problem, Spinner, Picture } from '../ui.js'
import { Items, choose } from './library.js'

/** The sections a portal can be asked to search. */
const SEARCHED = ['vod', 'series']
const MOST_CHANNELS = 40

export function Search() {
  const { api, nav, info } = useApp()
  const session = useSession()
  const { profile, live } = session
  const [text, setText] = useState('')
  const [asked, setAsked] = useState('')

  const found = useLoad(async (signal) => {
    if (!asked) return null
    const sections = info.sections.filter((s) => SEARCHED.includes(s.id))
    // A section the portal will not search is left out, not a failure of the rest.
    const lists = await Promise.all(sections.map((s) => api.items(profile.id, { section: s.id, category: '*', search: asked }, 1, signal).then(
      (page) => ({ section: s, items: page.items }),
      (error) => ({ section: s, items: [], error }),
    )))
    const failed = lists.find((l) => l.error)
    if (failed && lists.every((l) => l.error)) throw failed.error
    return lists.filter((l) => l.items.length)
  }, [profile.id, asked])

  const wanted = asked.toLowerCase()
  const allChannels = (live.data && live.data.channels) || []
  const channels = asked ? allChannels.filter((c) => c.name.toLowerCase().includes(wanted)).slice(0, MOST_CHANNELS) : []
  const nothing = asked && found.data && found.data.length === 0 && channels.length === 0

  const submit = (event) => {
    event.preventDefault()
    setAsked(text.trim())
  }

  return html`<div class="column pad">
    <form class="search" role="search" onSubmit=${submit}>
      <input type="search" name="q" data-focus="first" placeholder="Channels, films, series" aria-label="Search"
        autocomplete="off" autocapitalize="off" spellcheck=${false} enterkeyhint="search"
        value=${text} onInput=${(e) => setText(e.target.value)} />
      <button type="submit" class="button primary" data-focus>Search</button>
    </form>
    ${!asked && html`<p class="empty">Type a name and press Search. On a TV with no keyboard, search from a phone on the same network instead.</p>`}
    ${channels.length > 0 && html`<section>
      <h2>Channels</h2>
      <ul class="rows">
        ${channels.map((c) => html`<li key=${c.id}>
          <button type="button" class="button row-item" data-focus onClick=${() => session.playChannel(c, channels)}>
            <span class="channel-number">${c.number || ''}</span>
            <${Picture} cls="logo" src=${c.logo} fallback="" />
            <span class="item-text"><strong>${c.name}</strong></span>
            <span class="faint">▶</span>
          </button>
        </li>`)}
      </ul>
    </section>`}
    ${found.busy && asked && html`<${Spinner}>Searching…<//>`}
    ${found.error && html`<${Problem} error=${found.error} onRetry=${found.reload} />`}
    ${(found.data || []).map((l) => html`<section key=${l.section.id}>
      <h2>${l.section.title}</h2>
      <${Items} items=${l.items} posters=${true} first=${false} onChoose=${(item) => choose(nav, item, l.items, l.section.title)} />
    </section>`)}
    ${nothing && html`<p class="empty">Nothing found for “${asked}”.</p>`}
  </div>`
}
