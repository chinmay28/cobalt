/** A Storage, in memory. `refuse()` makes every write throw, as a full or private one does. */
export function memory() {
  const kept = new Map()
  let refusing = false
  return {
    getItem: (key) => (kept.has(key) ? kept.get(key) : null),
    setItem(key, value) {
      if (refusing) throw new Error('QuotaExceededError')
      kept.set(key, String(value))
    },
    removeItem: (key) => kept.delete(key),
    refuse() {
      refusing = true
    },
    kept,
  }
}
