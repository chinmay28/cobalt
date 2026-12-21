// Times, as they are shown.

const two = (n) => String(n).padStart(2, '0')

/** A time of day, "21:05", in the browser's own zone. */
export function clock(millis) {
  const d = new Date(millis)
  return `${two(d.getHours())}:${two(d.getMinutes())}`
}

/** A position or a length, "1:02:03" or "2:03". */
export function span(millis) {
  const s = Math.max(0, Math.floor(millis / 1000))
  const h = Math.floor(s / 3600)
  const m = Math.floor((s % 3600) / 60)
  return h > 0 ? `${h}:${two(m)}:${two(s % 60)}` : `${m}:${two(s % 60)}`
}

/** How much of something is left, "1 h 12 min left" or "8 min left". */
export function remaining(positionMs, lengthMs) {
  const minutes = Math.max(1, Math.round((lengthMs - positionMs) / 60_000))
  const h = Math.floor(minutes / 60)
  return h > 0 ? `${h} h ${minutes % 60} min left` : `${minutes} min left`
}

/** How far through a programme `now` is, 0 to 1. */
export function progress(programme, now) {
  const length = programme.end - programme.start
  if (length <= 0) return 0
  return Math.min(1, Math.max(0, (now - programme.start) / length))
}

/** The programme on at `now`, of a list ordered by start; undefined if none is. */
export function onNow(programmes, now) {
  return programmes.find((p) => p.start <= now && now < p.end)
}

/** A date as the guide asks for it, "2026-12-21", in the browser's own zone. */
export function dayOf(millis) {
  const d = new Date(millis)
  return `${d.getFullYear()}-${two(d.getMonth() + 1)}-${two(d.getDate())}`
}

/** The days a channel's guide offers: `back` days ago to tomorrow, as `{ date, label }`. */
export function guideDays(now, back) {
  const days = []
  for (let offset = -back; offset <= 1; offset++) {
    const d = new Date(now)
    d.setDate(d.getDate() + offset)
    const label =
      offset === 0 ? 'Today' : offset === 1 ? 'Tomorrow' : offset === -1 ? 'Yesterday'
        : d.toLocaleDateString(undefined, { weekday: 'short', day: 'numeric' })
    days.push({ date: dayOf(d.getTime()), label })
  }
  return days
}
