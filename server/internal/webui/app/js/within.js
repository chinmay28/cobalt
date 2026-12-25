// Where a search in the library looks: in the category on show, and no
// further. The rules are the Android app's (LibraryBrowser.find).

/** The category that holds everything, and the one for what was left part-way. */
export const ALL = '*'
export const CONTINUE = '~continue'

/**
 * The list to ask the portal for when `category` of `section` is on show and
 * `words` have been typed: the category's own list, or what in it matches.
 * All is the whole section, so only there does a search look through every
 * category. Null for what was left part-way, which is in hand and is not the
 * portal's to list or to search: see `named`.
 */
export function listing(section, category, words = '') {
  if (category === CONTINUE) return null
  const search = words.trim()
  return { section, category: category || ALL, ...(search ? { search } : {}) }
}

/** The `items` whose name holds `words`, whatever the case; all of them for no words. */
export function named(items, words = '') {
  const wanted = words.trim().toLowerCase()
  return wanted ? items.filter((item) => (item.name || '').toLowerCase().includes(wanted)) : items
}
