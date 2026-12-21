// Which episode comes before and after the one playing: the season's list as
// the portal orders it, or an album's tracks. The rules are the Android
// app's (browse/EpisodeOrder.kt).
//
// A film in a category has no neighbours, and neither has one of an
// episode's several files, which are the same episode over again. The order
// stops at the season's ends: the last episode of a season has no next.

const FIELDS = ['section', 'category', 'search', 'movie', 'season', 'episode', 'album']

/** Whether two queries ask for the same list. */
export function sameList(a, b) {
  if (!a || !b) return false
  return FIELDS.every((f) => (a[f] || (f === 'category' ? '*' : '')) === (b[f] || (f === 'category' ? '*' : '')))
}

/** Whether the list `item` came from is a season's, a series' or an album's, which the portal can be asked for. */
function listed(item) {
  const p = item.parent || {}
  return !p.episode && !!(p.season || p.movie || p.album)
}

/** Whether `item` is one of a run that plays in order: an episode, or a track of an album. */
export function inRun(item) {
  if (!item || !item.plays || (item.parent && item.parent.episode)) return false
  return item.kind === 'episode' || listed(item)
}

/**
 * The playable items either side of `item` in `items`, `{ previous, next }`
 * with null where there is none; null if it is not among them. What only
 * opens is passed over, and so is anything that came from another list than
 * `item` did: `items` may be what a search found, or what was left part-way.
 */
export function among(items, item) {
  const playable = items.filter((i) => i.plays && sameList(i.parent, item.parent))
  const at = playable.findIndex((i) => i.id === item.id)
  if (at < 0) return null
  return { previous: playable[at - 1] || null, next: playable[at + 1] || null }
}

const NONE = Object.freeze({ previous: null, next: null })

/**
 * The neighbours of `item`: `{ previous, next }`. `shown` is the list it was
 * picked from, if there is one, and `shownComplete` whether that list has
 * loaded to its end: where it is the episode's own season and settles the
 * answer, the portal is not asked. Otherwise the list `item` came from is
 * read through `fetch(query, page)` (resolving with `{ items, total,
 * totalKnown }`) a page at a time, `maxPages` at most, until the episode
 * after it turns up. A failure to read is no neighbour on that side.
 */
export async function around(item, { shown = [], shownComplete = false, fetch, maxPages = 30 } = {}) {
  if (!inRun(item)) return NONE
  // Only the list the episode itself came from says what is either side of it.
  const own = shown.length > 0 && shown.every((i) => sameList(i.parent, item.parent))
  const fromShown = own ? among(shown, item) : null
  if (fromShown && (fromShown.next || shownComplete)) return fromShown
  if (!listed(item) || !fetch) return fromShown || NONE
  const seen = new Map()
  for (let page = 1; page <= maxPages; page++) {
    let got
    try {
      got = await fetch(item.parent, page)
    } catch {
      break
    }
    const before = seen.size
    for (const i of got.items) if (!seen.has(i.id)) seen.set(i.id, i)
    const found = among([...seen.values()], item)
    if (found && found.next) return found
    if (!got.items.length || seen.size === before || (got.totalKnown && seen.size >= got.total)) break
  }
  return among([...seen.values()], item) || fromShown || NONE
}
