// Search: channels by name or number, from the list in hand, as the words are
// typed; and the portal's films and series, asked for once the typing stops.

import { html, useEffect, useState } from '../view.js'
import { useApp, useSession, useDeck, useLoad, Problem, Spinner, Picture } from '../ui.js'
import { matchChannels, MIN_LENGTH } from '../find.js'
import { Items, choose, useLeft } from './library.js'

/** The sections a portal can be asked to search. */
const SEARCHED = ['vod', 'series']
/** How long after the last key the portal is asked. */
const SETTLE_MS = 500

export function Search() {
  const { api, nav, info } = useApp()
  const deck = useDeck()
  const session = useSession()
  const { profile, live } = session
  const left = useLeft()
  const [text, setText] = useState('')
  const [asked, setAsked] = useState('')

  useEffect(() => {
    const wanted = text.trim()
    if (wanted.length < MIN_LENGTH) {
      setAsked('')
      return undefined
    }
    const timer = setTimeout(() => setAsked(wanted), SETTLE_MS)
    return () => clearTimeout(timer)
  }, [text])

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

  const typed = text.trim()
  const channels = matchChannels((live.data && live.data.channels) || [], typed)
  const settled = asked && asked === typed
  const nothing = settled && found.data && found.data.length === 0 && channels.length === 0

  const submit = (event) => {
    event.preventDefault()
    setAsked(typed.length >= MIN_LENGTH ? typed : '')
    if (document.activeElement && document.activeElement.blur && channels.length + ((found.data || []).length) > 0) document.activeElement.blur()
  }

  return html`<div class="column pad scroll">
    <form class="search" role="search" onSubmit=${submit}>
      <input type="search" name="q" data-focus="first" placeholder="Channel name or number, films, series" aria-label="Search"
        autocomplete="off" autocapitalize="off" autocorrect="off" spellcheck=${false} enterkeyhint="search"
        value=${text} onInput=${(e) => setText(e.target.value)} />
    </form>
    ${typed.length < MIN_LENGTH && html`<p class="empty">Type two letters or more: a channel’s name or its number, a film, a series.</p>`}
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
    ${found.busy && asked && html`<${Spinner}>Searching films and series…<//>`}
    ${found.error && html`<${Problem} error=${found.error} onRetry=${found.reload} />`}
    ${settled && (found.data || []).map((l) => html`<section key=${l.section.id}>
      <h2>${l.section.title}</h2>
      <${Items} items=${l.items} posters=${true} first=${false} left=${left.by}
        onChoose=${(item) => choose({ nav, deck }, item, l.items, l.section.title)} />
    </section>`)}
    ${nothing && html`<p class="empty">Nothing found for “${asked}”.</p>`}
  </div>`
}
