// Sizes, speeds and what is left, in words.

const UNITS = ['B', 'KB', 'MB', 'GB', 'TB']

/** "1.4 GB": a count of bytes to three figures at most. */
export function bytes(n) {
  if (!(n > 0)) return '0 B'
  let unit = 0
  let value = n
  while (value >= 1000 && unit < UNITS.length - 1) {
    value /= 1024
    unit++
  }
  if (unit === 0) return `${Math.round(value)} B`
  return `${value >= 100 ? Math.round(value) : value >= 10 ? value.toFixed(1) : value.toFixed(2)} ${UNITS[unit]}`
}

/** "3.2 MB/s". */
export const speed = (bytesPerSecond) => `${bytes(bytesPerSecond)}/s`

/** How long is left, from milliseconds: "45 s", "12 min", "2 h 5 min". */
export function left(ms) {
  const seconds = Math.max(0, Math.round(ms / 1000))
  if (seconds < 60) return `${seconds} s`
  const minutes = Math.round(seconds / 60)
  if (minutes < 60) return `${minutes} min`
  const hours = Math.floor(minutes / 60)
  return minutes % 60 ? `${hours} h ${minutes % 60} min` : `${hours} h`
}

/** A recording's length in minutes, in words: "30 min", "1 h", "1 h 30 min". */
export const minutes = (n) => left(n * 60_000)

const ACTIVE = new Set(['queued', 'running', 'storing'])
/** Whether a job is still to do or under way. */
export const isActive = (job) => ACTIVE.has(job.state)

/**
 * What can be done to the list as a whole: `{ pause, resume, cancel }`, each
 * true when there is something for it. They are for files: a recording is
 * stopped or cancelled by name, and a channel cannot be paused. Pause takes
 * the files waiting or under way, Resume the paused ones, Cancel both.
 */
export function forAll(jobs) {
  const files = jobs.filter((j) => j.kind === 'file')
  const going = files.some(isActive)
  const paused = files.some((j) => j.state === 'paused')
  return { pause: going, resume: paused, cancel: going || paused }
}

/**
 * What there is to clear off the list: `{ finished, failed }`. Clear finished
 * takes all that is over, but for what failed and may be tried again; Clear
 * failed takes every failure, those too.
 */
export function clears(jobs) {
  const failed = jobs.filter((j) => j.state === 'failed')
  const over = jobs.filter((j) => j.state === 'done' || j.state === 'cancelled')
  return { finished: over.length > 0 || failed.some((j) => !j.retryable), failed: failed.length > 0 }
}

/** "1 under way at 3.2 MB/s · 3 waiting · 2 paused · 12 saved · 1 failed", leaving out what there is none of. */
export function summary(jobs) {
  const count = (...states) => jobs.filter((j) => states.includes(j.state)).length
  const rate = jobs.filter((j) => j.state === 'running').reduce((sum, j) => sum + (j.rate || 0), 0)
  const under = count('running', 'storing')
  const parts = [
    under && `${under} under way${rate > 0 ? ` at ${speed(rate)}` : ''}`,
    count('queued') && `${count('queued')} waiting`,
    count('paused') && `${count('paused')} paused`,
    count('done') && `${count('done')} saved`,
    count('failed') && `${count('failed')} failed`,
  ].filter(Boolean)
  return parts.length ? parts.join(' · ') : 'Nothing under way'
}

/** How a job is doing, in a line. `now` is the time, for a recording's end. */
export function progressLine(job, now) {
  const sent = bytes(job.bytes)
  switch (job.state) {
    case 'queued':
      return job.bytes > 0 ? `Waiting · ${sent} sent so far` : 'Waiting'
    case 'paused':
      return job.bytes > 0 ? `Paused · ${sent} sent so far` : 'Paused'
    case 'storing':
      return 'SAND is storing it…'
    case 'done':
      return job.kind === 'live' ? `Recorded · ${sent}` : `Saved · ${sent}`
    case 'cancelled':
      return 'Cancelled'
    case 'failed':
      return job.error || 'It could not be saved'
    default:
  }
  const rate = job.rate > 0 ? speed(job.rate) : 'starting…'
  if (job.kind === 'live') {
    const ends = job.endsAt ? Date.parse(job.endsAt) : 0
    return [`${sent} saved`, ends > now && `${left(ends - now)} left`, rate].filter(Boolean).join(' · ')
  }
  if (job.total > 0) {
    const eta = job.rate > 0 ? `${left(((job.total - job.bytes) / job.rate) * 1000)} left` : ''
    return [`${sent} of ${bytes(job.total)}`, rate, eta].filter(Boolean).join(' · ')
  }
  return `${sent} · ${rate}`
}
