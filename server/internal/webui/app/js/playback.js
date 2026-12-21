// Putting a stream on a <video>: by itself where the browser can play it (a
// file anywhere, HLS in Safari), through hls.js for HLS elsewhere, through
// mpegts.js for a raw transport stream. Which of those it is in the browser
// in hand is `engine.js`'s to say.
//
// The two libraries are fetched the first time something needs them, and
// never from anywhere but this server.

/* global Hls, mpegts */

import { capabilities, engineFor } from './engine.js'

const scripts = new Map()

/** Loads a script once; later calls share the first one's outcome. */
function script(src) {
  if (!scripts.has(src)) {
    scripts.set(src, new Promise((resolve, reject) => {
      const el = document.createElement('script')
      el.src = src
      el.onload = resolve
      el.onerror = () => {
        scripts.delete(src)
        reject(new Error(`could not load ${src}`))
      }
      document.head.append(el)
    }))
  }
  return scripts.get(src)
}

const MEDIA_ERRORS = {
  1: 'Playback was stopped',
  2: 'The stream broke off',
  3: 'The stream could not be decoded',
  4: 'This browser cannot play this stream\u2019s format',
}

/** A <video>'s own complaint, in words. */
export function mediaError(video) {
  const error = video.error
  return (error && MEDIA_ERRORS[error.code]) || 'The player failed'
}

/**
 * Starts `video` on a stream ticket, `{ kind, url }`, as the server gave it.
 *
 *  - `live`: a stream with no end and no seeking
 *  - `startAt`: seconds in to start from, for something that can seek
 *  - `onDropped(why)`: the engine gave up; the video element's own `error`
 *    and `ended` are the caller's to listen for
 *  - `onBlocked()`: the browser will not start sound without a tap or a key
 *
 * Returns `{ detach() }`. After `detach()` nothing more is reported and the
 * video is empty again.
 */
export function attach(video, ticket, { live = false, startAt = 0, onDropped = () => {}, onBlocked = () => {} } = {}) {
  let gone = false
  let engine = null
  let after = null
  const dropped = (why) => {
    if (!gone) onDropped(why)
  }
  const url = new URL(ticket.url, location.href).href

  const play = () => {
    const started = video.play()
    if (started) started.catch((error) => {
      if (!gone && error && error.name === 'NotAllowedError') onBlocked()
    })
  }

  const direct = () => {
    video.src = url
    if (startAt > 0) {
      const seek = () => {
        video.removeEventListener('loadedmetadata', seek)
        if (!gone) video.currentTime = startAt
      }
      video.addEventListener('loadedmetadata', seek)
    }
    play()
  }

  const viaHls = async () => {
    await script('/vendor/hls.min.js')
    if (gone) return
    if (!Hls.isSupported()) return dropped('This browser cannot play HLS streams')
    const hls = new Hls({ startPosition: startAt > 0 ? startAt : -1 })
    engine = () => hls.destroy()
    let mended = false
    hls.on(Hls.Events.ERROR, (_event, data) => {
      if (!data.fatal) return
      // A decoder hiccup is worth one go at mending in place.
      if (data.type === Hls.ErrorTypes.MEDIA_ERROR && !mended) {
        mended = true
        hls.recoverMediaError()
        return
      }
      dropped(data.type === Hls.ErrorTypes.NETWORK_ERROR ? 'The stream broke off' : 'The stream could not be played')
    })
    hls.on(Hls.Events.MANIFEST_PARSED, play)
    hls.loadSource(url)
    hls.attachMedia(video)
  }

  const viaMpegts = async () => {
    await script('/vendor/mpegts.js')
    if (gone) return
    if (!mpegts.isSupported()) return dropped('This browser cannot play MPEG-TS streams')
    mpegts.LoggingControl.enableAll = false
    const player = mpegts.createPlayer(
      { type: 'mpegts', isLive: live, url },
      { enableWorker: false, lazyLoad: false, autoCleanupSourceBuffer: true, liveBufferLatencyChasing: false },
    )
    engine = () => {
      try {
        player.pause()
        player.unload()
        player.detachMediaElement()
      } catch {
        // Half torn down already.
      }
      player.destroy()
    }
    player.on(mpegts.Events.ERROR, (type) => {
      dropped(type === mpegts.ErrorTypes.NETWORK_ERROR ? 'The stream broke off' : 'The stream could not be played')
    })
    // The server hung up. For a live stream that is a drop, once what has
    // arrived has been shown.
    player.on(mpegts.Events.LOADING_COMPLETE, () => {
      if (!live) return
      const buffered = video.buffered.length ? video.buffered.end(video.buffered.length - 1) - video.currentTime : 0
      after = setTimeout(() => dropped('The stream ended'), Math.min(10, Math.max(0, buffered)) * 1000)
    })
    player.attachMediaElement(video)
    player.load()
    play()
  }

  // Which way depends on the browser: see engine.js.
  const ways = { native: async () => direct(), direct: async () => direct(), hlsjs: viaHls, mpegts: viaMpegts }
  const way = ways[engineFor(ticket.kind, capabilities(window, video))]
  if (way) way().catch(() => dropped('The player could not be loaded'))
  else Promise.resolve().then(() => dropped('This browser cannot play this kind of stream'))

  return {
    detach() {
      if (gone) return
      gone = true
      clearTimeout(after)
      if (engine) engine()
      engine = null
      video.pause()
      video.removeAttribute('src')
      video.load()
    },
  }
}
