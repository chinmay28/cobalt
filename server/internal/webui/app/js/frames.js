// A still of each channel, grabbed from the picture while it plays, to show
// on its tile the next time; and the rule for which still stands for a
// category. The stills are small JPEGs kept in this browser, the newest
// `limit` of them for each portal: they are pictures of what this screen
// showed, and too big to send to the server with everything else.

/** A still is this wide at most: enough for a tile, two across a phone. */
export const FRAME_WIDTH = 320

/**
 * The size to keep a still at, for a picture `width` by `height`: no wider
 * than `max`, the same shape, never enlarged. Null when there is no picture.
 */
export function frameSize(width, height, max = FRAME_WIDTH) {
  if (!(width > 0) || !(height > 0)) return null
  if (width <= max) return { width: Math.round(width), height: Math.round(height) }
  return { width: max, height: Math.max(1, Math.round((height * max) / width)) }
}

/**
 * Whether a picture is nothing but black: what a player hands over before
 * it has drawn, or for a stream it will not let be copied. `rgba` is four
 * bytes to a pixel. A black still is not worth keeping over an older one.
 */
export function blank(rgba) {
  for (let i = 0; i + 2 < rgba.length; i += 4) {
    if (rgba[i] > 24 || rgba[i + 1] > 24 || rgba[i + 2] > 24) return false
  }
  return true
}

/**
 * Which channel's still stands for each category: the channel watched last
 * in it that has one. `recent` is channel ids, the one watched last first;
 * `has(id)` says whether a still is kept for a channel; `listsOf(id)` gives
 * the ids of the categories a channel is in (none, for a channel that has
 * gone). Returns a Map of category id to channel id; a category nobody has
 * watched anything in is not in it.
 */
export function covers(recent, has, listsOf) {
  const found = new Map()
  for (const id of recent) {
    if (!has(id)) continue
    for (const list of listsOf(id)) if (!found.has(list)) found.set(list, id)
  }
  return found
}

const frameKey = (profileId, channelId) => `cobalt.frame.${profileId}.${channelId}`
const indexKey = (profileId) => `cobalt.frames.${profileId}.index`

/**
 * The stills kept for each portal, in a Storage (getItem, setItem,
 * removeItem). At most `limit` to a portal: the one kept longest ago goes
 * first. A Storage that is full loses the older half and is tried once more;
 * if it still refuses, the still is not kept and nothing else is lost.
 */
export class Frames {
  constructor(storage, limit = 40) {
    this.storage = storage
    this.limit = Math.max(1, limit)
    this.listeners = new Set()
  }

  subscribe(listener) {
    this.listeners.add(listener)
    return () => this.listeners.delete(listener)
  }

  /** Channel ids with a still, the one kept last first. */
  ids(profileId) {
    try {
      const list = JSON.parse(this.storage.getItem(indexKey(profileId)) || '[]')
      return Array.isArray(list) ? list.filter((id) => typeof id === 'string') : []
    } catch {
      return []
    }
  }

  /** The still of a channel, as a data: URL; null if there is none. */
  get(profileId, channelId) {
    try {
      return this.storage.getItem(frameKey(profileId, channelId)) || null
    } catch {
      return null
    }
  }

  /** Keeps `url` (a data: URL) as the still of a channel. Says whether it was kept. */
  set(profileId, channelId, url) {
    if (!profileId || !channelId || !url) return false
    let ids = [channelId, ...this.ids(profileId).filter((id) => id !== channelId)]
    ids = this.trim(profileId, ids, this.limit)
    for (let attempt = 0; attempt < 2; attempt++) {
      try {
        this.storage.setItem(frameKey(profileId, channelId), url)
        this.storage.setItem(indexKey(profileId), JSON.stringify(ids))
        this.changed()
        return true
      } catch {
        // Full: the older half makes room, once.
        ids = this.trim(profileId, ids, Math.max(1, Math.floor(ids.length / 2)))
      }
    }
    // Not kept: the index must not name a still that is not there.
    try {
      this.storage.removeItem(frameKey(profileId, channelId))
      this.storage.setItem(indexKey(profileId), JSON.stringify(ids.filter((id) => id !== channelId)))
    } catch {
      // Nothing more to be done about a Storage that refuses everything.
    }
    this.changed()
    return false
  }

  /** Forgets the stills of a portal: they go with it. */
  forget(profileId) {
    this.trim(profileId, this.ids(profileId), 0)
    try {
      this.storage.removeItem(indexKey(profileId))
    } catch {
      // As above.
    }
    this.changed()
  }

  trim(profileId, ids, keep) {
    for (const id of ids.slice(keep)) {
      try {
        this.storage.removeItem(frameKey(profileId, id))
      } catch {
        // As above.
      }
    }
    return ids.slice(0, keep)
  }

  changed() {
    for (const listener of this.listeners) listener()
  }
}

/**
 * A still of what a <video> is showing, as a JPEG data: URL; null when it
 * is showing nothing, shows only black, or will not be copied.
 */
export function still(video, doc = document) {
  const size = video && frameSize(video.videoWidth, video.videoHeight)
  if (!size || video.readyState < 2) return null
  try {
    const canvas = doc.createElement('canvas')
    canvas.width = size.width
    canvas.height = size.height
    const pen = canvas.getContext('2d')
    pen.drawImage(video, 0, 0, size.width, size.height)
    if (blank(pen.getImageData(0, 0, size.width, size.height).data)) return null
    return canvas.toDataURL('image/jpeg', 0.6)
  } catch {
    return null
  }
}
