// A stretch of the clock that a grid of channels sets its programmes out
// against. The rules are the Android app's (GuideGrid.kt).

export const HALF_HOUR = 30 * 60 * 1000
/** A gap shorter than this is not shown: the programme after it takes it up. */
export const MIN_GAP = 2 * 60 * 1000
/** A portal with more channels than this is not asked for every one's guide at once. */
export const MAX_CHANNELS = 1500

export class GridWindow {
  constructor(start, end) {
    if (!(end > start)) throw new RangeError('a window ends after it starts')
    this.start = start
    this.end = end
    Object.freeze(this)
  }

  /** `hours` of the clock from the half hour `now` is in. */
  static at(now, hours = 3) {
    const start = now - (((now % HALF_HOUR) + HALF_HOUR) % HALF_HOUR)
    return new GridWindow(start, start + hours * 2 * HALF_HOUR)
  }

  get length() { return this.end - this.start }

  /** Where `at` falls across the window: 0 at its start, 1 at its end, and no further either way. */
  fraction(at) {
    return Math.min(1, Math.max(0, (at - this.start) / this.length))
  }

  /** The half hours in the window, from its start; its end is not one of them. */
  ticks() {
    const out = []
    for (let t = this.start; t < this.end; t += HALF_HOUR) out.push(t)
    return out
  }

  /**
   * `programmes` (`{ start, end, … }`) as cells, `{ programme, start, end }`,
   * that fill the window from end to end, in order. A programme is cut to
   * the part of it inside the window, and to what the one before it left;
   * one wholly outside is left out. Time nothing is listed for is a cell
   * with a null programme, unless it is under MIN_GAP, which the programme
   * after it takes up. With nothing to show, one empty cell spans the window.
   */
  cells(programmes) {
    const out = []
    let cursor = this.start
    for (const p of [...programmes].sort((a, b) => a.start - b.start)) {
      if (cursor >= this.end) break
      let from = Math.max(p.start, cursor)
      const to = Math.min(p.end, this.end)
      if (to <= from) continue
      if (from - cursor > 0 && from - cursor < MIN_GAP) from = cursor
      if (from > cursor) out.push({ programme: null, start: cursor, end: from })
      out.push({ programme: p, start: from, end: to })
      cursor = to
    }
    if (cursor < this.end) {
      const last = out[out.length - 1]
      // A sliver at the end goes to the last programme rather than standing alone.
      if (last && last.programme && this.end - cursor < MIN_GAP) out[out.length - 1] = { ...last, end: this.end }
      else out.push({ programme: null, start: cursor, end: this.end })
    }
    return out
  }
}
