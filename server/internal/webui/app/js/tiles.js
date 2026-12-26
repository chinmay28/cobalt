// A phone's walls of tiles: what a category's tile shows where it has no
// picture of its own, and which of the two levels (the wall of categories,
// or the list one of them opens into) is on show. The rules are the Android
// app's (browse/Tiles.kt), so a category is the same colour in both.

/** How many colours the tiles of categories are tinted with. */
export const TINTS = 8

/**
 * Which of the `TINTS` colours a category's tile takes: 0 to `TINTS - 1`,
 * the same for the same title wherever it is listed. The title is hashed as
 * Java hashes a string, over its UTF-16 units, so both apps agree.
 */
export function tint(title) {
  const text = String(title || '').trim()
  let hash = 0
  for (let i = 0; i < text.length; i++) hash = (Math.imul(hash, 31) + text.charCodeAt(i)) >>> 0
  return hash % TINTS
}

const letters = (word) => [...word].filter((ch) => /[\p{L}\p{N}]/u.test(ch))

/**
 * One or two characters to stand for a title: the first letters of its first
 * two words ("World News" is WN), or the first two of its only word ("Sport"
 * is Sp). Marks and symbols are passed over ("★ Favourites" is Fa); a title
 * with no letter or digit in it gives nothing.
 */
export function monogram(title) {
  const words = String(title || '').split(/\s+/).map(letters).filter((w) => w.length)
  if (!words.length) return ''
  if (words.length === 1) return words[0][0].toUpperCase() + (words[0][1] || '').toLowerCase()
  return (words[0][0] + words[1][0]).toUpperCase()
}

/** The two levels of a phone's list with categories. */
export const Level = Object.freeze({ WALL: 'wall', LIST: 'list' })

/**
 * The level a portal's live TV opens on: the list it was left on
 * (`remembered`, a category's id), or with none remembered the wall of
 * categories to choose one from.
 */
export const startsOn = (remembered) => (remembered ? Level.LIST : Level.WALL)

/**
 * Whether channels are shown as tiles: on a phone they are, unless a list was
 * chosen (`choice` is 'tiles', 'list' or null for never chosen); a television
 * keeps its list, with the picture beside it.
 */
export const tiled = (choice, phone) => phone && choice !== 'list'
