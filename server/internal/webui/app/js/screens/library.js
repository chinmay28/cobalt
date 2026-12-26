// The library: films, series, radio, karaoke and the audio club, each a list
// of things that play or open into more.

import { html, useCallback, useEffect, useMemo, useRef, useState } from '../view.js'
import { useApp, useSession, useLanding, useActions, useDeck, useNarrow, usePrefs, held, Sentinel, Button, Problem, Spinner, Picture, Bar, Header } from '../ui.js'
import { Action } from '../keys.js'
import { remaining } from '../timetext.js'
import { arrange } from '../categories.js'
import { ALL, CONTINUE, listing, named } from '../within.js'
import { useCategoryEntries, CategoryWall } from './categories.js'
import { SaveDialog } from './save.js'

/** How long after the last key a search is asked of the portal. */
const SETTLE_MS = 450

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
 * `siblings` are the list it was chosen from and `complete` whether that is
 * all of it, for the episode before and after; `under` is where it was found,
 * to say beneath its title.
 */
export function choose({ nav, deck }, item, siblings, under, complete = false) {
  if (item.plays) {
    deck.play({ play: { item }, queue: siblings.filter((i) => i.plays), under, shown: siblings, shownComplete: complete })
  } else if (item.numbered && item.numbered.length) {
    nav.push('list', { title: item.name, under, fixed: item.numbered, from: item })
  } else if (item.opens) {
    nav.push('list', { title: item.name, under, query: item.opens, from: item })
  } else {
    nav.toast('There is nothing to play here')
  }
}

/** A length as the portal gives it: minutes as a bare number, or already in words. */
const length = (duration) => (/^\d+$/.test(duration) ? `${duration} min` : duration)
const facts = (item) => [item.year, item.rating && `★ ${item.rating}`, item.duration && length(item.duration)].filter(Boolean).join(' · ')

/** What was left part-way in each item of a portal, by item id, kept up to date. */
export function useLeft() {
  const { book } = useApp()
  const { profile } = useSession()
  const [turn, setTurn] = useState(0)
  useEffect(() => book.subscribe(() => setTurn((n) => n + 1)), [book])
  return useMemo(() => {
    const entries = book.entries(profile.id)
    return { entries, by: new Map(entries.map((e) => [e.item.id, e])) }
  }, [turn, profile.id])
}

/**
 * Items, as posters or as rows. `onChoose(item)` when one is picked,
 * `onHold(item)` when one is held, `onLook(item)` when the focus comes to
 * one, `onEnd()` when the end of the list comes into view. `left` is what
 * was left part-way, by item id, to mark the ones begun.
 */
export function Items({ items, posters, onChoose, onHold, onLook, onEnd, left, first = true }) {
  const near = (event) => {
    const el = event.target.closest('[data-index]')
    if (!el) return
    const index = Number(el.dataset.index)
    if (onLook) onLook(items[index])
    if (onEnd && index >= items.length - 12) onEnd()
  }
  return html`<ul class=${posters ? 'cards' : 'rows'} onFocusIn=${near}>
    ${items.map((item, index) => {
      const begun = left && left.get(item.id)
      const part = begun && begun.lengthMs > 0 ? begun.positionMs / begun.lengthMs : 0
      return html`<li key=${`${item.id}-${index}`}>
        <button type="button" class=${`button ${posters ? 'card-item' : 'row-item'}`} data-focus=${first && index === 0 ? 'first' : ''}
          data-index=${index} onClick=${() => onChoose(item)} ...${onHold ? held(() => onHold(item)) : {}}>
          ${posters && html`<${Picture} cls="poster" src=${item.poster} fallback=${item.name} />`}
          ${!posters && item.episodeNumber > 0 && !(item.parent && item.parent.episode) && html`<span class="channel-number">${item.episodeNumber}</span>`}
          <span class="item-text">
            <strong class="clamp">${item.name}</strong>
            <span class="muted small">${[facts(item), begun && begun.lengthMs > 0 && remaining(begun.positionMs, begun.lengthMs)].filter(Boolean).join(' · ') || (item.plays ? '' : 'Opens')}</span>
            ${begun && html`<${Bar} value=${part} />`}
          </span>
          ${!posters && html`<span class="faint">${item.plays ? '▶' : '›'}</span>`}
        </button>
      </li>`
    })}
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

/** Words typed into a search box, and the same once the typing has stopped. */
function useSettled(key) {
  const [words, setWords] = useState('')
  const [settled, setSettled] = useState('')
  useEffect(() => {
    setWords('')
    setSettled('')
  }, [key])
  useEffect(() => {
    const wanted = words.trim()
    if (wanted === settled) return undefined
    if (!wanted) {
      setSettled('')
      return undefined
    }
    const timer = setTimeout(() => setSettled(wanted), SETTLE_MS)
    return () => clearTimeout(timer)
  }, [words])
  return [words, setWords, settled]
}

function Find({ placeholder, words, onWords }) {
  return html`<input type="search" class="find" data-focus placeholder=${placeholder} aria-label=${placeholder} autocomplete="off"
    autocapitalize="off" spellcheck=${false} enterkeyhint="search" value=${words} onInput=${(e) => onWords(e.target.value)} />`
}

/** The posters-or-list choice for the library, kept for next time. */
function useLayout(section) {
  const prefs = usePrefs()
  const narrow = useNarrow()
  const kept = prefs.view('library')
  const posters = hasPosters(section) && (kept ? kept === 'posters' : true)
  const toggle = () => prefs.setView('library', posters ? 'list' : 'posters')
  return { posters, toggle, offered: hasPosters(section), narrow }
}

export function Library({ active }) {
  const app = useApp()
  const { nav, info } = app
  const { profile, saving: saving_ } = useSession()
  const deck = useDeck()
  const prefs = usePrefs()
  const [section, setSection] = useState('vod')
  const [chosen, setChosen] = useState({})
  const [looking, setLooking] = useState(null)
  const [saving, setSaving] = useState(null)
  const meta = info.sections.find((s) => s.id === section) || info.sections[0]
  const layout = useLayout(section)

  const left = useLeft()
  const begun = useMemo(() => left.entries.filter((e) => (e.item.section || 'vod') === section), [left, section])

  const { entries, busy: fetching } = useCategoryEntries(section)
  const kept = prefs.categories(profile.id, section)
  const shelf = useMemo(() => arrange(entries, kept, [ALL]), [entries, kept.pinned.join(), kept.hidden.join()])
  const wanted = chosen[section]
  const category = wanted === CONTINUE
    ? (begun.length ? CONTINUE : ALL)
    : shelf.shown.some((e) => e.id === wanted) ? wanted : ALL
  const setCategory = (id) => setChosen((c) => ({ ...c, [section]: id }))
  // A phone starts a section with categories on the wall of them, and goes back to it.
  const wall = layout.narrow && meta.hasCategories && wanted === undefined
  // What is typed is looked for in the category on show: another category starts again.
  const [words, setWords, asked] = useSettled(`${section} ${category}`)

  // What was left part-way is in hand, and searched as it is typed; the rest is the portal's to find.
  const continuing = category === CONTINUE
  // Nothing is asked of the portal while the wall of categories is what is on show.
  const query = useMemo(() => (wall ? null : listing(section, category, asked)), [wall, section, category, asked])
  const fetched = useItems(query)
  const items = useMemo(() => (continuing ? named(begun.map((e) => e.item), words) : fetched.items), [continuing, begun, words, fetched.items])
  const looked = continuing ? words.trim() : asked
  const under = meta.title

  const pick = (id) => {
    setSection(id)
    setLooking(null)
  }
  const manage = () => nav.push('categories', { scope: section, title: `${meta.title} categories`, onChoose: setCategory })
  const pin = (entry) => {
    const on = !kept.isPinned(entry.id)
    prefs.setCategories(profile.id, section, kept.withPinned(entry.id, on))
    nav.toast(on ? `${entry.title} pinned to the top` : `${entry.title} unpinned`)
  }
  const onChoose = (item) => {
    const entry = continuing && left.by.get(item.id)
    if (entry) deck.play({ play: { item }, queue: [item], under: entry.under })
    else choose({ nav, deck }, item, items, under, fetched.done)
  }
  const onHold = info.saves ? (item) => setSaving({ item, under: [under] }) : undefined

  useActions(active && !saving, ({ action }) => {
    if (action !== Action.MENU) return false
    manage()
    return true
  })

  const column = useRef(null)
  const cat = (e, kind) => html`<${Button} key=${e.id} kind="group" current=${e.id === category} onPress=${() => setCategory(e.id)}
    onHold=${kind === 'fixed' ? undefined : () => pin(e)}>
    <span class="grow">${kind === 'pinned' ? '📌 ' : ''}${e.title}</span>
  <//>`
  const current = category === CONTINUE ? { title: 'Continue watching' } : shelf.shown.find((e) => e.id === category) || { title: 'All' }
  // Where a search looks, by name: the category, or in All the whole section.
  const within = category === ALL ? meta.title : current.title

  return html`<div class="library">
    <div class="chips" aria-label="Sections" data-focus-group>
      ${info.sections.map((s) => html`<${Button} key=${s.id} kind="chip" current=${s.id === section} onPress=${() => pick(s.id)}>${s.title}<//>`)}
      ${layout.narrow && info.saves && html`<${Button} kind="chip downloads" onPress=${() => nav.push('downloads', {})}>↓ Downloads${saving_ > 0 ? ` · ${saving_}` : ''}<//>`}
    </div>
    ${wall
      ? html`<${CategoryWall} title=${meta.title} shelf=${shelf} busy=${fetching}
          first=${begun.length ? [{ id: CONTINUE, title: 'Continue watching', count: begun.length }] : []}
          onChoose=${setCategory} onPin=${pin} onManage=${manage} />`
      : html`<div class="split">
      ${meta.hasCategories && !layout.narrow && html`<aside class="groups" aria-label="Categories" data-focus-group>
        ${begun.length > 0 && html`<${Button} kind="group" current=${category === CONTINUE} onPress=${() => setCategory(CONTINUE)}>
          <span class="grow">Continue watching</span><span class="count">${begun.length}</span>
        <//>`}
        ${shelf.fixed.map((e) => cat(e, 'fixed'))}
        ${shelf.pinned.length > 0 && html`<span class="groups-title">Pinned</span>`}
        ${shelf.pinned.map((e) => cat(e, 'pinned'))}
        ${shelf.pinned.length > 0 && shelf.rest.length > 0 && html`<span class="groups-title">More</span>`}
        ${shelf.rest.map((e) => cat(e, 'rest'))}
        <${Button} kind="manage" onPress=${manage}>Pin & hide…<//>
        ${shelf.hidden.length > 0 && html`<span class="muted small hidden-count">${shelf.hidden.length} hidden</span>`}
      </aside>`}
      <div class="column framed">
        <header class="bar-top tools">
          ${layout.narrow && meta.hasCategories
            ? html`<${Button} kind="chip back" label="Back to categories" onPress=${() => setCategory(undefined)}>‹ ${current.title}<//>`
            : html`<h1 class="clamp">${looked ? `“${looked}” in ${within}` : current.title}</h1>`}
          <span class="grow"></span>
          <${Find} placeholder=${`Find in ${within}`} words=${words} onWords=${setWords} />
          ${layout.offered && html`<${Button} kind="quiet" label=${layout.posters ? 'Show as a list' : 'Show as posters'} onPress=${layout.toggle}>${layout.posters ? '☰' : '▦'}<//>`}
          ${info.saves && query && asked && items.length > 0 && html`<${Button} kind="quiet" onPress=${() => setSaving({ query, title: `${within}: ${asked}`, under: [under] })}>↓ All<//>`}
        </header>
        <div class="scroll" ref=${column}>
          ${items.length > 0 && html`<${Items} items=${items} posters=${layout.posters} left=${left.by}
            onChoose=${onChoose} onHold=${onHold} onLook=${setLooking} onEnd=${continuing || fetched.done ? undefined : fetched.more} />`}
          ${fetched.busy && html`<${Spinner}>${asked ? 'Searching…' : `Fetching ${meta.title.toLowerCase()}…`}<//>`}
          ${fetched.error && html`<${Problem} error=${fetched.error} onRetry=${fetched.retry} />`}
          ${(continuing || fetched.done) && items.length === 0 && html`<p class="empty">${looked ? `Nothing in ${within} matches “${looked}”.` : 'The portal has nothing here.'}</p>`}
        </div>
        ${!layout.narrow && html`<footer class="keys-hint">OK open${info.saves ? ' · hold OK download' : ''} · ≡ categories</footer>`}
      </div>
    </div>`}
    ${!layout.narrow && html`<${About} item=${looking} />`}
    ${saving && html`<${SaveDialog} what=${saving} onClose=${() => setSaving(null)} />`}
  </div>`
}

/**
 * A list opened from another: a series' seasons, a season's episodes, an
 * album's tracks. Either `query`, fetched a page at a time, or `fixed`, items
 * already in hand. `from` is the item that was opened, to download whole.
 */
export function List({ title, under, query, fixed, from, active }) {
  const { nav, info } = useApp()
  const deck = useDeck()
  const narrow = useNarrow()
  const [words, setWords, asked] = useSettled(title)
  const searched = useMemo(() => (query && asked ? { ...query, search: asked } : query), [query, asked])
  const fetched = useItems(fixed ? null : searched)
  const lower = words.trim().toLowerCase()
  const items = fixed ? fixed.filter((i) => !lower || i.name.toLowerCase().includes(lower)) : fetched.items
  const left = useLeft()
  const [looking, setLooking] = useState(null)
  const [saving, setSaving] = useState(null)
  const where = [under, title].filter(Boolean).join(' · ')
  const folders = [under, title].filter(Boolean)
  const column = useRef(null)
  useLanding(column, items.length > 0, active && !saving)
  const complete = fixed ? !lower : fetched.done && !asked
  return html`<div class="page">
    <${Header} title=${title} under=${under}>
      <${Find} placeholder="Find in this list" words=${words} onWords=${setWords} />
      ${info.saves && from && html`<${Button} kind="quiet" onPress=${() => setSaving({ item: from, under: under ? [under] : [] })}>↓ Download all<//>`}
    <//>
    <div class="column pad" ref=${column}>
      ${items.length > 0 && html`<${Items} items=${items} posters=${false} left=${left.by}
        onChoose=${(item) => choose({ nav, deck }, item, items, where, complete)}
        onHold=${info.saves ? (item) => setSaving({ item, under: folders }) : undefined} onLook=${setLooking}
        onEnd=${fixed || fetched.done ? undefined : fetched.more} />`}
      ${fetched.busy && html`<${Spinner}>Fetching…<//>`}
      ${fetched.error && html`<${Problem} error=${fetched.error} onRetry=${fetched.retry} />`}
      ${(fixed ? items.length === 0 : fetched.done && items.length === 0) && html`<p class="empty">${lower || asked ? 'Nothing here matches that.' : 'The portal has nothing here.'}</p>`}
    </div>
    ${!narrow && html`<${About} item=${looking} />`}
    ${saving && html`<${SaveDialog} what=${saving} onClose=${() => setSaving(null)} />`}
  </div>`
}
