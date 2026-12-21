// Finding channels in the list in hand. The rules are the Android app's
// (SearchModel.kt).

/** Text shorter than this searches nothing by name; a number of any length finds its channel. */
export const MIN_LENGTH = 2
export const MAX_CHANNELS = 30

/**
 * The channels whose name holds every word of `query`, or whose number is
 * it: the one with that number first, then names that begin with the first
 * word, then the rest, each by number. `most` at the most.
 */
export function matchChannels(channels, query, most = MAX_CHANNELS) {
  const text = query.trim().toLowerCase()
  const words = text.split(/\s+/).filter(Boolean)
  if (!words.length) return []
  const number = /^\d+$/.test(text) ? Number(text) : null
  const byName = text.length >= MIN_LENGTH
  const rank = (c) => (c.number === number ? 0 : c.name.toLowerCase().startsWith(words[0]) ? 1 : 2)
  return channels
    .filter((c) => (number !== null && c.number === number) || (byName && words.every((w) => c.name.toLowerCase().includes(w))))
    .map((c) => ({ c, r: rank(c) }))
    .sort((a, b) => a.r - b.r || (a.c.number || 0) - (b.c.number || 0))
    .slice(0, most)
    .map((x) => x.c)
}
