// Which way a stream is played in the browser in hand.
//
// There are four ways: the browser plays it itself ('direct' for a file,
// 'native' for HLS where the browser has HLS built in, as Safari does),
// hls.js feeds it to Media Source Extensions ('hlsjs'), or mpegts.js does the
// same for a raw transport stream ('mpegts').
//
// An iPhone has no Media Source Extensions that mpegts.js can use, so a raw
// transport stream cannot be played there at all: the server is asked to send
// it as HLS instead (see `wantsHls`), which the iPhone plays itself. Safari
// anywhere is given HLS the same way, because only what the browser plays
// itself can be sent on to an Apple TV with AirPlay, and because Safari's
// own player decodes Dolby sound that Media Source Extensions will not take.

/**
 * What a browser can do, from its `window` and a `<video>`: `{ mediaSource,
 * managedMediaSource, nativeHls, apple }`.
 */
export function capabilities(win, video) {
  const can = video && typeof video.canPlayType === 'function' ? video.canPlayType('application/vnd.apple.mpegurl') : ''
  const nav = win.navigator || {}
  return {
    mediaSource: typeof win.MediaSource === 'function',
    managedMediaSource: typeof win.ManagedMediaSource === 'function',
    nativeHls: can === 'probably' || can === 'maybe',
    apple: /^Apple/.test(nav.vendor || ''),
  }
}

/** Whether HLS is left to the browser's own player. */
const hlsItself = (caps) => caps.nativeHls && (caps.apple || !(caps.mediaSource || caps.managedMediaSource))

/**
 * Whether the server should send a raw transport stream as HLS: where the
 * browser plays HLS itself, and either is Safari or has nothing mpegts.js
 * could use.
 */
export function wantsHls(caps) {
  return caps.nativeHls && (caps.apple || !caps.mediaSource)
}

/**
 * How a ticket of `kind` ('hls', 'mpegts' or 'file') is played with `caps`:
 * 'native', 'hlsjs', 'mpegts' or 'direct'; null if this browser cannot.
 */
export function engineFor(kind, caps) {
  switch (kind) {
    case 'hls':
      if (hlsItself(caps)) return 'native'
      if (caps.mediaSource || caps.managedMediaSource) return 'hlsjs'
      return caps.nativeHls ? 'native' : null
    case 'mpegts':
      return caps.mediaSource ? 'mpegts' : null
    default:
      return 'direct'
  }
}
