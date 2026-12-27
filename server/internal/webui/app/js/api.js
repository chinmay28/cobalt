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

  /**
   * One request. `body` is sent as JSON; `raw`, in its place, is JSON text
   * already, sent as it is.
   */
  async call(method, path, body, signal, raw) {
    const text = raw !== undefined ? raw : body === undefined ? undefined : JSON.stringify(body)
    let response
    try {
      response = await this.fetcher(path, {
        method,
        signal,
        credentials: 'same-origin',
        headers: text === undefined ? {} : { 'Content-Type': 'application/json' },
        body: text,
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
  /**
   * Keeps a value for the profile on the server, under `name`: `json` is
   * JSON text, or null to forget it.
   */
  keep(id, name, json) {
    const path = `/api/profiles/${enc(id)}/kept/${enc(name)}`
    return json === null ? this.call('DELETE', path) : this.call('PUT', path, undefined, undefined, json)
  }
  /** What was said between the server and the portals: `{ version, system, now, entries }`. */
  diagnostics(signal) { return this.call('GET', '/api/diagnostics', undefined, signal) }
  clearDiagnostics() { return this.call('DELETE', '/api/diagnostics') }

  // --- going by a VPS ---

  /**
   * How the VPS stands: `{ target, publicKey, ready, on, tunnel, mirror, setup, … }`.
   * Everything below answers with the same, as it then is.
   */
  vps(signal) { return this.call('GET', '/api/vps', undefined, signal) }
  /** Says which machine: `{ host, port, user }`. Makes the key for it. */
  aimVps(target) { return this.call('PUT', '/api/vps', target) }
  setUpVps() { return this.call('POST', '/api/vps/setup', {}) }
  /** Agrees to the machine that showed `fingerprint`. */
  trustVps(fingerprint) { return this.call('POST', '/api/vps/setup/trust', { fingerprint }) }
  cancelVps() { return this.call('POST', '/api/vps/setup/cancel', {}) }
  switchVps(on) { return this.call('PUT', '/api/vps/on', { on }) }
  forgetVps() { return this.call('DELETE', '/api/vps') }

  // --- the clients of one VPS (see control.js) ---

  /** How this server stands among the clients of its VPS: `{ client, primary, isPrimary, inCharge, canClaim, direct, policy }`. */
  standing(signal) { return this.call('GET', '/api/vps/control/standing', undefined, signal) }
  /** Takes the primary's part; rejects with PRIMARY_HELD while another holds it. Resolves with the standing. */
  claimPrimary() { return this.call('POST', '/api/vps/control/primary', {}) }
  resignPrimary() { return this.call('DELETE', '/api/vps/control/primary') }
  /** Every client, for the primary: `[{ id, name, policy, direct, seen, accessed, primary }]`. */
  clients(signal) { return this.call('GET', '/api/vps/control/clients', undefined, signal) }
  /** `change` is `{ policy }` (an id, or '' for none) and/or `{ direct }`. */
  setClient(id, change) { return this.call('PUT', `/api/vps/control/clients/${enc(id)}`, change) }
  removeClient(id) { return this.call('DELETE', `/api/vps/control/clients/${enc(id)}`) }
  policies(signal) { return this.call('GET', '/api/vps/control/policies', undefined, signal) }
  /** Keeps a policy, new when it has no id. Resolves with it as kept. */
  savePolicy(policy) {
    return policy.id
      ? this.call('PUT', `/api/vps/control/policies/${enc(policy.id)}`, policy)
      : this.call('POST', '/api/vps/control/policies', policy)
  }
  deletePolicy(id) { return this.call('DELETE', `/api/vps/control/policies/${enc(id)}`) }
  /** What was watched, newest first: `{ entries, next }`; `next` is the `before` of the page after, 0 for none. */
  watched({ client = '', before = 0, limit = 50 } = {}, signal) {
    return this.call('GET', `/api/vps/control/audit?client=${enc(client)}&before=${before}&limit=${limit}`, undefined, signal)
  }
  /** This server's portals as a policy names them: `[{ id, name, key }]`. */
  vpsPortals(signal) { return this.call('GET', '/api/vps/portals', undefined, signal) }
  /** A portal's genres and a section's categories with nothing narrowed, which only the primary is given. */
  allGenres(id, signal) { return this.call('GET', `/api/profiles/${enc(id)}/live?all=1`, undefined, signal).then((live) => live.genres) }
  allCategories(id, section, signal) {
    return this.call('GET', `/api/profiles/${enc(id)}/library/${enc(section)}/categories?all=1`, undefined, signal)
  }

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
  // --- saving (the paths say sand: SAND's share was the first place there was) ---

  /** Where things are saved: `{ url, user, hasPassword }`, with an empty `url` when nowhere yet. */
  sand(signal) { return this.call('GET', '/api/sand', undefined, signal) }
  /** Has the server try a place out (`{ kind: 'share', url, user, password, folder }` or `{ kind: 'folder', path }`), and keep it if it will do. */
  saveSand(share) { return this.call('PUT', '/api/sand', share) }
  forgetSand() { return this.call('DELETE', '/api/sand') }

  /** What is being saved, waiting and done: `{ jobs, share }`, oldest first. */
  transfers(signal) { return this.call('GET', '/api/transfers', undefined, signal) }
  /** `action` is 'cancel', 'stop' (a recording: keep what there is) or 'retry'. */
  transferAction(id, action) { return this.call('POST', `/api/transfers/${enc(id)}/${enc(action)}`, {}) }
  removeTransfer(id) { return this.call('DELETE', `/api/transfers/${enc(id)}`) }
  clearTransfers() { return this.call('POST', '/api/transfers/clear', {}) }
  /** Takes every download that failed off the list, those that could be tried again too. */
  clearFailedTransfers() { return this.call('POST', '/api/transfers/clear-failed', {}) }
  /** Does `action` ('cancel', 'pause' or 'resume') to every file it can be done to. */
  allTransfers(action) { return this.call('POST', `/api/transfers/${enc(action)}`, {}) }

  /** Records a channel for `minutes` from now. Resolves with the job. */
  record(id, channel, minutes) { return this.call('POST', `/api/profiles/${enc(id)}/record`, { channel, minutes }) }
  /**
   * Starts working out what saving `what` would send: `{ item, under }` for
   * a title and what it holds, or `{ query, title, under }` for a whole list.
   * Resolves with `{ id }`, to ask `plan(id)` about.
   */
  startPlan(id, what) { return this.call('POST', `/api/profiles/${enc(id)}/plans`, what) }
  /** `{ files, bytes, sized, unknown, listing, measuring, truncated, error, folder }`. */
  plan(planId, signal) { return this.call('GET', `/api/plans/${enc(planId)}`, undefined, signal) }
  /** Queues what the plan found. Resolves with `{ queued }`. */
  queuePlan(planId) { return this.call('POST', `/api/plans/${enc(planId)}/queue`, {}) }
  async dropPlan(planId) {
    try {
      await this.call('DELETE', `/api/plans/${enc(planId)}`)
    } catch {
      // It lapses by itself.
    }
  }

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
