// Talking to the Cobalt server this page came from.

/**
 * A request that did not work out. `code` is the server's word for why
 * ("PORTAL_MAC_NOT_REGISTERED"), or one of two made here: "UNREACHABLE" when
 * the server did not answer at all, "ABORTED" when the page stopped waiting.
 */
export class ApiError extends Error {
  constructor(code, message, more = {}) {
    super(message || code)
    this.name = 'ApiError'
    this.code = code
    /** The HTTP status the server answered with; 0 if it did not answer. */
    this.http = more.http || 0
    /** The portal's own words, where it had any. */
    this.detail = more.detail || ''
    /** The HTTP status the portal or the stream server answered with, where that was the trouble. */
    this.status = more.status || 0
    /** For a profile that is not valid: field name to reason. */
    this.fields = more.fields || {}
  }
}

/**
 * The server's API. `fetcher` is `fetch`, or something that stands in for it.
 *
 * Every method resolves with the answer's JSON (undefined for an answer with
 * none) or rejects with an ApiError; nothing else is ever thrown.
 */
export class Api {
  constructor(fetcher = (...a) => fetch(...a)) {
    this.fetcher = fetcher
  }

  async call(method, path, body, signal) {
    let response
    try {
      response = await this.fetcher(path, {
        method,
        signal,
        credentials: 'same-origin',
        headers: body === undefined ? {} : { 'Content-Type': 'application/json' },
        body: body === undefined ? undefined : JSON.stringify(body),
      })
    } catch (cause) {
      if (signal && signal.aborted) throw new ApiError('ABORTED', 'stopped waiting')
      throw new ApiError('UNREACHABLE', 'the Cobalt server did not answer')
    }
    if (response.status === 204) return undefined
    let json
    try {
      json = await response.json()
    } catch {
      json = undefined
    }
    if (response.ok) return json
    const said = json && typeof json === 'object' ? json : {}
    throw new ApiError(said.code || 'HTTP', said.error || `HTTP ${response.status}`, {
      http: response.status, detail: said.detail, status: said.status, fields: said.fields,
    })
  }

  info(signal) { return this.call('GET', '/api/info', undefined, signal) }
  login(password) { return this.call('POST', '/api/login', { password }) }
  logout() { return this.call('POST', '/api/logout', {}) }

  profiles(signal) { return this.call('GET', '/api/profiles', undefined, signal) }
  createProfile(draft) { return this.call('POST', '/api/profiles', draft) }
  updateProfile(id, draft) { return this.call('PUT', `/api/profiles/${enc(id)}`, draft) }
  deleteProfile(id) { return this.call('DELETE', `/api/profiles/${enc(id)}`) }

  /** Logs in to the profile's portal: `{ account: [{name, value}], cleartext }`. */
  open(id, signal) { return this.call('POST', `/api/profiles/${enc(id)}/open`, {}, signal) }
  /** Says the profile is still in use, so the server keeps its login. */
  ping(id) { return this.call('POST', `/api/profiles/${enc(id)}/ping`, {}) }

  /** `{ genres, channels, favourites }`. */
  live(id, refresh = false, signal) {
    return this.call('GET', `/api/profiles/${enc(id)}/live${refresh ? '?refresh=1' : ''}`, undefined, signal)
  }
  setFavourites(id, ids) { return this.call('PUT', `/api/profiles/${enc(id)}/favourites`, { ids }) }

  /** What is on a channel now and next. */
  epgNow(id, channel, signal) {
    return this.call('GET', `/api/profiles/${enc(id)}/epg/now?ch=${enc(channel)}`, undefined, signal)
  }
  /** A channel's programmes for a day, "2026-12-21". */
  epgDay(id, channel, date, signal) {
    return this.call('GET', `/api/profiles/${enc(id)}/epg/day?ch=${enc(channel)}&date=${enc(date)}`, undefined, signal)
  }
  /** Every channel's programmes for the next `hours`: channel id to programmes. */
  epgGrid(id, hours, signal) {
    return this.call('GET', `/api/profiles/${enc(id)}/epg/grid?hours=${hours}`, undefined, signal)
  }

  categories(id, section, signal) {
    return this.call('GET', `/api/profiles/${enc(id)}/library/${enc(section)}/categories`, undefined, signal)
  }
  /** `{ items, total, totalKnown, pageSize }` for a query, one page of it. */
  items(id, query, page = 1, signal) {
    return this.call('POST', `/api/profiles/${enc(id)}/library/items`, { query, page }, signal)
  }

  /**
   * A fresh stream of `what`: `{ channel: id }`, `{ item }` or
   * `{ catchup: programmeId }`. Resolves with a ticket,
   * `{ id, kind: 'hls'|'mpegts'|'file', url, seekable, type }`.
   */
  play(id, what, signal) { return this.call('POST', `/api/profiles/${enc(id)}/play`, what, signal) }
  /** Says a stream is finished with. Never rejects: it is only a courtesy. */
  async release(streamId) {
    try {
      await this.call('DELETE', `/api/streams/${enc(streamId)}`)
    } catch {
      // It will lapse by itself.
    }
  }
}

const enc = encodeURIComponent
