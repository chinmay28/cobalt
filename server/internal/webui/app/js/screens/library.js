// The library: films, series, radio, karaoke and the audio club, each a list
// of things that play or open into more.

import { html, useCallback, useEffect, useMemo, useRef, useState } from '../view.js'
import { useApp, useSession, useLoad, useLanding, Sentinel, Button, Problem, Spinner, Picture, Bar, Header } from '../ui.js'
import { remaining } from '../timetext.js'

/** The category that holds everything. */
const ALL = '*'

/**
 * A list from the library, a page at a time: `{ items, busy, done, error,
 * more, retry }`. `more()` fetches the next page, if there is one and nothing
 * is being fetched; the first is fetched without asking. A null query is an
 * empty list.
 */
export function useItems(query) {
  const { api } = useApp()
  const { profile } = useSession()
  const key = query ? `${profile.id} ${JSON.stringify(query)}` : ''
  const box = useRef(null)
  const [, redraw] = useState(0)
  if (!box.current || box.current.key !== key) {
    box.current = { key, items: [], page: 0, done: !query, busy: false, error: null }
  }
  const more = useCallback(async () => {
    const b = box.current
    if (b.busy || b.done || b.error) return
    b.busy = true
    redraw((n) => n + 1)
    try {
      const got = await api.items(profile.id, query, b.page + 1)
      if (box.current !== b) return
      b.page += 1
      b.items = b.items.concat(got.items)
      b.done = got.items.length === 0
        || (got.totalKnown ? b.items.length >= got.total : got.pageSize > 0 && got.items.length < got.pageSize)
    } catch (error) {
      if (box.current !== b) return
      b.error = error
    }
    b.busy = false
    redraw((n) => n + 1)
  }, [key])
  useEffect(() => {
    more()
  }, [key])
  const retry = useCallback(() => {
    box.current.error = null
    more()
  }, [more])
  return { ...box.current, more, retry }
}

/**
 * What choosing an item does: plays it, or opens the list it leads to.
 * `siblings` are the list it was chosen from, for what plays next; `under` is
 * where it was found, to say beneath its title.
 */
export function choose(nav, item, siblings, under) {
  if (item.plays) {
    // An episode or a track is followed by the next; a film is not.
    const run = item.kind === 'episode' || item.section !== 'vod'
    nav.push('player', { play: { item }, queue: run ? siblings.filter((i) => i.plays) : [item], under })
  } else if (item.numbered && item.numbered.length) {
    nav.push('list', { title: item.name, under, fixed: item.numbered })
  } else if (item.opens) {
    nav.push('list', { title: item.name, under, query: item.opens })
  } else {
    nav.toast('There is nothing to play here')
  }
}

/** A length as the portal gives it: minutes as a bare number, or already in words. */
const length = (duration) => (/^\d+$/.test(duration) ? `${duration} min` : duration)
const facts = (item) => [item.year, item.rating && `★ ${item.rating}`, item.duration && length(item.duration)].filter(Boolean).join(' · ')

/**
 * Items, as posters or as rows. `onChoose(item)` when one is picked,
 * `onLook(item)` when the focus comes to one, `onEnd()` when the end of the
 * list comes into view.
 */
export function Items({ items, posters, onChoose, onLook, onEnd, first = true }) {
  const near = (event) => {
    const el = event.target.closest('[data-index]')
    if (!el) return
    const index = Number(el.dataset.index)
    if (onLook) onLook(items[index])
    if (onEnd && index >= items.length - 12) onEnd()
  }
  return html`<ul class=${posters ? 'cards' : 'rows'} onFocusIn=${near}>
    ${items.map((item, index) => html`<li key=${`${item.id}-${index}`}>
      <button type="button" class=${`button ${posters ? 'card-item' : 'row-item'}`} data-focus=${first && index === 0 ? 'first' : ''}
        data-index=${index} onClick=${() => onChoose(item)}>
        ${posters && html`<${Picture} cls="poster" src=${item.poster} fallback=${item.name} />`}
        ${!posters && item.episodeNumber > 0 && html`<span class="channel-number">${item.episodeNumber}</span>`}
        <span class="item-text">
          <strong class="clamp">${item.name}</strong>
          <span class="muted small">${facts(item) || (item.plays ? '' : 'Opens')}</span>
        </span>
        ${!posters && html`<span class="faint">${item.plays ? '▶' : '›'}</span>`}
      </button>
    </li>`)}
    ${onEnd && html`<${Sentinel} onSeen=${onEnd} />`}
  </ul>`
}

/** A line or two about the item the focus is on. */
function About({ item }) {
  if (!item) return html`<footer class="about"></footer>`
  return html`<footer class="about">
    <strong>${item.name}</strong>
    <span class="muted"> ${[facts(item), item.genres].filter(Boolean).join(' · ')}</span>
    ${item.description && html`<p class="muted clamp">${item.description}</p>`}
  </footer>`
}

const hasPosters = (section) => section === 'vod' || section === 'series'

export function Library() {
  const { api, nav, info, book } = useApp()
  const { profile } = useSession()
  const [section, setSection] = useState('vod')
  const [category, setCategory] = useState(ALL)
  const [looking, setLooking] = useState(null)
  const meta = info.sections.find((s) => s.id === section)

  const categories = useLoad(
    (signal) => (meta.hasCategories ? api.categories(profile.id, section, signal) : Promise.resolve([])),
    [profile.id, section],
  )
  const list = useMemo(() => {
    const got = categories.data || []
    return got.some((c) => c.id === ALL) ? got : [{ id: ALL, title: 'All' }, ...got]
  }, [categories.data])
  const query = useMemo(() => ({ section, category }), [section, category])
  const items = useItems(query)

  // What was left part-way, read again whenever any of it changes.
  const [kept, setKept] = useState(0)
  useEffect(() => book.subscribe(() => setKept((n) => n + 1)), [book])
  const left = useMemo(() => book.entries(profile.id), [kept, profile.id])

  const pick = (id) => {
    setSection(id)
    setCategory(ALL)
    setLooking(null)
  }
  const resume = (entry) => nav.push('player', { play: { item: entry.item }, queue: [entry.item], under: entry.under })

  return html`<div class="library">
    <div class="chips" aria-label="Sections" data-focus-group>
      ${info.sections.map((s) => html`<${Button} key=${s.id} kind="chip" current=${s.id === section} onPress=${() => pick(s.id)}>${s.title}<//>`)}
    </div>
    ${left.length > 0 && html`<section class="continue" aria-label="Continue watching">
      <h2>Continue watching</h2>
      <ul class="strip">
        ${left.map((e) => html`<li key=${e.item.id}>
          <button type="button" class="button row-item resume" data-focus onClick=${() => resume(e)}>
            <span class="item-text">
              <strong class="clamp">${e.item.name}</strong>
              <span class="muted small">${[e.under, e.lengthMs > 0 && remaining(e.positionMs, e.lengthMs)].filter(Boolean).join(' · ')}</span>
              ${e.lengthMs > 0 && html`<${Bar} value=${e.positionMs / e.lengthMs} />`}
            </span>
          </button>
        </li>`)}
      </ul>
    </section>`}
    <div class="split">
      ${meta.hasCategories && html`<aside class="groups" aria-label="Categories" data-focus-group>
        ${list.map((c) => html`<${Button} key=${c.id} kind="group" current=${c.id === category} onPress=${() => setCategory(c.id)}>${c.title}<//>`)}
      </aside>`}
      <div class="column">
        ${items.items.length > 0 && html`<${Items} items=${items.items} posters=${hasPosters(section)}
          onChoose=${(item) => choose(nav, item, items.items, meta.title)} onLook=${setLooking} onEnd=${items.done ? undefined : items.more} />`}
        ${items.busy && html`<${Spinner}>Fetching ${meta.title.toLowerCase()}…<//>`}
        ${items.error && html`<${Problem} error=${items.error} onRetry=${items.retry} />`}
        ${items.done && items.items.length === 0 && html`<p class="empty">The portal has nothing here.</p>`}
      </div>
    </div>
    <${About} item=${looking} />
  </div>`
}

/**
 * A list opened from another: a series' seasons, a season's episodes, an
 * album's tracks. Either `query`, fetched a page at a time, or `fixed`, items
 * already in hand.
 */
export function List({ title, under, query, fixed, active }) {
  const { nav } = useApp()
  const fetched = useItems(fixed ? null : query)
  const items = fixed || fetched.items
  const [looking, setLooking] = useState(null)
  const where = [under, title].filter(Boolean).join(' · ')
  const column = useRef(null)
  useLanding(column, items.length > 0, active)
  return html`<div class="page">
    <${Header} title=${title} under=${under} />
    <div class="column pad" ref=${column}>
      ${items.length > 0 && html`<${Items} items=${items} posters=${false}
        onChoose=${(item) => choose(nav, item, items, where)} onLook=${setLooking}
        onEnd=${fixed || fetched.done ? undefined : fetched.more} />`}
      ${fetched.busy && html`<${Spinner}>Fetching…<//>`}
      ${fetched.error && html`<${Problem} error=${fetched.error} onRetry=${fetched.retry} />`}
      ${!fixed && fetched.done && items.length === 0 && html`<p class="empty">The portal has nothing here.</p>`}
    </div>
    <${About} item=${looking} />
  </div>`
}
