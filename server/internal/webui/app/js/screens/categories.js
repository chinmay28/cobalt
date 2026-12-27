// All of a portal's categories in one list: to find one by name, pin it to
// the top, move a pinned one up or down, or hide it. The same list serves
// live TV (`scope` is 'itv') and each section of the library (its id).

import { html, useMemo, useState } from '../view.js'
import { useApp, useSession, useLoad, usePrefs, held, Button, Header, Spinner } from '../ui.js'
import { arrange, matching, counts } from '../categories.js'
import { tint, monogram } from '../tiles.js'

/** The ids of the lists that are always at the top of live TV. */
export const LIVE_FIXED = ['all', 'fav', 'recent']

/**
 * A portal's categories for a scope, as entries (`{ id, title, count }`)
 * with the ones that are always there first: `{ entries, fixed, busy }`.
 */
export function useCategoryEntries(scope) {
  const { api } = useApp()
  const { profile, live, favourites, recent } = useSession()
  const isLive = scope === 'itv'
  const fetched = useLoad(
    (signal) => (isLive ? Promise.resolve(null) : api.categories(profile.id, scope, signal)),
    [profile.id, scope],
  )
  return useMemo(() => {
    if (isLive) {
      const channels = (live.data && live.data.channels) || []
      const genres = (live.data && live.data.genres) || []
      const per = counts(channels)
      const known = new Set(channels.map((c) => c.id))
      return {
        fixed: LIVE_FIXED,
        busy: !live.data,
        entries: [
          { id: 'all', title: 'All', count: channels.length },
          { id: 'fav', title: '★ Favourites', count: [...favourites].filter((id) => known.has(id)).length },
          { id: 'recent', title: 'Recent', count: recent.filter((id) => known.has(id)).length },
          ...genres.filter((g) => g.id !== '*').map((g) => ({ id: `g:${g.id}`, title: g.title, count: per.get(g.id) || 0 })),
        ],
      }
    }
    const got = fetched.data || []
    const all = got.find((c) => c.id === '*')
    return {
      fixed: ['*'],
      busy: fetched.busy && !fetched.data,
      entries: [{ id: '*', title: all ? all.title : 'All' }, ...got.filter((c) => c.id !== '*').map((c) => ({ id: c.id, title: c.title }))],
    }
  }, [isLive, live.data, favourites, recent, fetched.data, fetched.busy])
}

/**
 * A phone's way into a list with categories: a wall of tiles, one to a
 * category, the ones that are always there first, then the pinned, then the
 * rest. `onChoose(id)` when one is tapped, `onPin(entry)` when one that can
 * be pinned is held, `onManage()` for the list that pins and hides. `first`
 * are tiles to go before the shelf's own (`{ id, title, count }`), `current`
 * the id of the category that was open last, and `busy` says the portal has
 * not answered yet.
 */
export function CategoryWall({ title, shelf, first = [], current, busy = false, pictures, onChoose, onPin, onManage }) {
  const tile = (e, kind) => {
    const shot = pictures && pictures.get(e.id)
    return html`<li key=${e.id}>
    <button type="button" class=${`button tile t${tint(e.title)} ${shot ? 'shot' : ''}`} aria-current=${e.id === current ? 'true' : undefined}
      data-focus onClick=${() => onChoose(e.id)} ...${held(kind === 'fixed' ? undefined : () => onPin(e))}>
      ${shot && html`<img class="tile-shot" src=${shot} alt="" decoding="async" />`}
      <span class="tile-top">
        <span class="tile-mark" aria-hidden="true">${monogram(e.title) || '▦'}</span>
        ${e.count !== undefined && html`<span class="count">${e.count}</span>`}
      </span>
      <strong class="clamp">${kind === 'pinned' ? '📌 ' : ''}${e.title}</strong>
    </button>
  </li>`
  }
  const shown = first.length + shelf.shown.length
  return html`<div class="column framed">
    <header class="bar-top wall-head">
      <h1>${title}</h1>
      <span class="muted">${shown} ${shown === 1 ? 'category' : 'categories'}</span>
      <span class="grow"></span>
      <${Button} kind="quiet" onPress=${onManage}>≡ Pin & hide<//>
    </header>
    <div class="scroll">
      <ul class="tiles" aria-label="Categories">
        ${first.map((e) => tile(e, 'fixed'))}
        ${shelf.fixed.map((e) => tile(e, 'fixed'))}
        ${shelf.pinned.map((e) => tile(e, 'pinned'))}
        ${shelf.rest.map((e) => tile(e, 'rest'))}
      </ul>
      ${busy && html`<${Spinner}>Fetching categories…<//>`}
      ${shelf.hidden.length > 0 && html`<p class="muted small">${shelf.hidden.length} hidden</p>`}
    </div>
  </div>`
}

export function Categories({ scope, title = 'Categories', onChoose }) {
  const { nav } = useApp()
  const { profile } = useSession()
  const prefs = usePrefs()
  const { entries, fixed, busy } = useCategoryEntries(scope)
  const [words, setWords] = useState('')
  const kept = prefs.categories(profile.id, scope)
  const whole = arrange(entries, kept, fixed)
  const shelf = matching(whole, words)
  const present = (id) => entries.some((e) => e.id === id)
  const change = (next) => prefs.setCategories(profile.id, scope, next)
  const choose = (entry) => {
    if (onChoose) onChoose(entry.id)
    nav.back()
  }

  const row = (entry, kind, index) => html`<li class="cat-row" key=${entry.id}>
    <button type="button" class="button cat-name" data-focus=${kind === 'fixed' && index === 0 ? 'first' : ''} onClick=${() => choose(entry)} disabled=${kind === 'hidden'}>
      <span class="grow clamp">${kind === 'pinned' ? '📌 ' : ''}${entry.title}</span>
      ${entry.count !== undefined && html`<span class="muted small">${entry.count}</span>`}
    </button>
    ${kind === 'pinned' && html`
      <${Button} kind="quiet" label=${`Move ${entry.title} up`} onPress=${() => change(kept.moved(entry.id, -1, present))}>▲<//>
      <${Button} kind="quiet" label=${`Move ${entry.title} down`} onPress=${() => change(kept.moved(entry.id, 1, present))}>▼<//>
      <${Button} kind="quiet" onPress=${() => change(kept.withPinned(entry.id, false))}>Unpin<//>`}
    ${kind === 'rest' && html`
      <${Button} kind="quiet" onPress=${() => change(kept.withPinned(entry.id, true))}>Pin<//>
      <${Button} kind="quiet" onPress=${() => change(kept.withHidden(entry.id, true))}>Hide<//>`}
    ${kind === 'hidden' && html`<${Button} kind="quiet" onPress=${() => change(kept.withHidden(entry.id, false))}>Show<//>`}
  </li>`

  const nothing = !shelf.shown.length && !shelf.hidden.length
  return html`<div class="page">
    <${Header} title=${title} under="Find one by name, pin it to the top, or hide it" />
    <div class="column pad cats">
      <input type="search" data-focus placeholder="Find a category" aria-label="Find a category" autocomplete="off" autocapitalize="off"
        spellcheck=${false} enterkeyhint="search" value=${words} onInput=${(e) => setWords(e.target.value)} />
      ${busy && html`<${Spinner}>Fetching categories…<//>`}
      ${nothing && !busy && html`<p class="empty">${words ? `No category has “${words.trim()}” in its name.` : 'This portal has no categories here.'}</p>`}
      <ul>${shelf.fixed.map((e, i) => row(e, 'fixed', i))}</ul>
      ${shelf.pinned.length > 0 && html`<h2>Pinned</h2><ul>${shelf.pinned.map((e, i) => row(e, 'pinned', i))}</ul>`}
      ${shelf.rest.length > 0 && html`<h2>${shelf.pinned.length || shelf.fixed.length ? 'More' : 'Categories'}</h2><ul>${shelf.rest.map((e, i) => row(e, 'rest', i))}</ul>`}
      ${shelf.hidden.length > 0 && html`<h2>Hidden</h2><ul>${shelf.hidden.map((e, i) => row(e, 'hidden', i))}</ul>`}
    </div>
  </div>`
}
