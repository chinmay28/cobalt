// The clients that go by one VPS: who is the primary, what a policy leaves
// of a portal, and what was watched, in words. The rules are the server's
// (internal/control) and the Android app's (io.cobalt.vps.Control).

/** The section a rule names for live TV; the library's are the portal's own. */
export const LIVE = 'live'

/** The rule `policy` has for `section` of the portal with key `portal`; null for none. */
export function ruleFor(policy, portal, section) {
  return ((policy && policy.rules) || []).find((r) => r.portal === portal && r.section === section) || null
}

/**
 * `policy` with `section` of `portal` narrowed to `categories`
 * (`[{ id, title }]`; none lists nothing), or as the portal has it for null.
 * Nothing else of the policy changes, and `policy` itself does not.
 */
export function withRule(policy, portal, portalName, section, categories) {
  const rest = (policy.rules || []).filter((r) => !(r.portal === portal && r.section === section))
  if (categories === null) return { ...policy, rules: rest }
  const was = (policy.rules || []).findIndex((r) => r.portal === portal && r.section === section)
  const rule = { portal, portalName, section, categories: categories.map((c) => ({ id: c.id, title: c.title })) }
  const rules = [...rest]
  rules.splice(was < 0 ? rules.length : was, 0, rule)
  return { ...policy, rules }
}

/** `categories` with `category` in if it was out, and out if it was in. */
export function toggled(categories, category) {
  return categories.some((c) => c.id === category.id)
    ? categories.filter((c) => c.id !== category.id)
    : [...categories, { id: category.id, title: category.title }]
}

/** The rules of `policy` for portals other than those with the keys in `known`. */
export function elsewhere(policy, known) {
  return ((policy && policy.rules) || []).filter((r) => !known.includes(r.portal))
}

/** What a policy narrows, in a line: "Live TV to 2 categories · Video club to 1". */
export function narrows(policy, titles = {}) {
  const rules = (policy && policy.rules) || []
  if (!rules.length) return 'Narrows nothing yet.'
  const parts = rules.map((r) => {
    const n = r.categories.length
    return `${titles[r.section] || (r.section === LIVE ? 'Live TV' : r.section)} to ${n === 0 ? 'nothing' : n === 1 ? '1 category' : `${n} categories`}`
  })
  return parts.join(' · ')
}

const DAY = 24 * 3600 * 1000

/** How long ago `iso` was at `now` (ms), roughly: "today", "3 days ago", "never" for none. */
export function ago(iso, now) {
  if (!iso) return 'never'
  const days = Math.floor((now - Date.parse(iso)) / DAY)
  if (days < 1) return 'today'
  if (days === 1) return 'yesterday'
  if (days < 60) return `${days} days ago`
  return `${Math.round(days / 30)} months ago`
}

/**
 * How things stand for this client, as the VPS gave it (`standing`), in
 * words: `{ title, body, canClaim, isPrimary }`. The primary holds its part
 * by what it last accessed, and by nothing else.
 */
export function primacy(standing, now) {
  const { primary, isPrimary, canClaim } = standing
  if (isPrimary) {
    return {
      isPrimary, canClaim: false, title: 'This is the primary client',
      body: 'It writes the policies, says which client is under which, and can read what was watched. Another client can take its place once this one has watched nothing for a week.',
    }
  }
  if (!primary) {
    return {
      isPrimary, canClaim: true, title: 'Nobody is the primary client yet',
      body: 'Until one is, every client can write the policies, say which client is under which, read what was watched, and switch the proxy off. Become the primary to keep that to this client.',
    }
  }
  const name = primary.name || 'Another client'
  if (canClaim) {
    return {
      isPrimary, canClaim, title: `${name} is the primary client`,
      body: primary.accessed
        ? `It has watched nothing for over a week (last accessed ${ago(primary.accessed, now)}), so this client can take its place.`
        : 'It has watched nothing yet, so this client can take its place.',
    }
  }
  const left = Math.max(1, Math.ceil((Date.parse(primary.heldUntil) - now) / DAY))
  return {
    isPrimary, canClaim, title: `${name} is the primary client`,
    body: `It last accessed something ${ago(primary.accessed, now)}. Its place can be taken only after a week in which it watches nothing: ${left === 1 ? 'a day' : `${left} days`} from now, if it watches nothing more.`,
  }
}

/**
 * What there is to say of one client, for the primary: `[[name, value]]`.
 * `when(iso)` writes a moment out. Last accessed is when it last played
 * something by the VPS, and is what the primary's week is counted from.
 */
export function metrics(client, now, when) {
  const at = (iso) => (iso ? `${when(iso)} (${ago(iso, now)})` : 'Never')
  const rows = [['Last accessed', at(client.accessed)], ['Last seen', at(client.seen)], ['First seen', at(client.since)]]
  if (client.primary) {
    rows.push(['Primary', client.accessed
      ? `Its place can be taken from ${when(new Date(Date.parse(client.accessed) + 7 * DAY).toISOString())}, if it watches nothing more`
      : 'Its place can be taken now: it has watched nothing'])
  }
  return rows
}

/** How this client stands, in a line, for the settings; empty when the VPS has not said. */
export function standingLine(control) {
  const s = control && control.standing
  if (!s) return ''
  const under = s.policy ? `Lists and searches are narrowed by “${s.policy.name}”.` : 'Nothing is narrowed here.'
  if (s.isPrimary) return `This is the primary client. ${under}`
  return `${s.primary ? `${s.primary.name || 'Another client'} is the primary client.` : 'Nobody is the primary client yet, so every client is in charge.'} ${under}`
}

const KINDS = { channel: 'Channel', catchup: 'From the archive', film: 'Film', episode: 'Episode', radio: 'Radio', karaoke: 'Karaoke', audioclub: 'Audio' }

/** One thing that was watched, for a row: `{ title, under }`. */
export function played(entry) {
  const parts = [KINDS[entry.kind] || entry.kind, entry.under, entry.category, entry.portal].filter(Boolean)
  return { title: entry.title, under: parts.join(' · ') }
}

/** The entries with a `day` heading wherever the day changes, by `dayOf(iso)`. */
export function byDay(entries, dayOf) {
  const out = []
  let last = null
  for (const e of entries) {
    const day = dayOf(e.at)
    if (day !== last) out.push({ day })
    last = day
    out.push({ entry: e })
  }
  return out
}
