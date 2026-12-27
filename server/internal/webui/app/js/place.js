// Where things are saved: a share on the network (SAND Harbor's, a NAS's, any
// WebDAV server) or a folder on the machine the Cobalt server runs on. The
// server keeps it and tries it out; these are the rules the page goes by to
// show it and to ask for it. (The Android app's are in save/Place.kt.)

/** The kinds of place there are. */
export const SHARE = 'share'
export const FOLDER = 'folder'

/** The kind of what the server keeps. One with no kind is a share: an older server's answer. */
export function kindOf(kept) {
  return kept && kept.kind === FOLDER ? FOLDER : SHARE
}

/** Whether there is somewhere to save to. */
export function isSet(kept) {
  if (!kept) return false
  if (typeof kept.configured === 'boolean') return kept.configured
  return !!(kept.url || kept.path)
}

/** The place in a line: a folder's path, or a share's address and the folder in it. '' if there is none. */
export function placeLine(kept) {
  if (!isSet(kept)) return ''
  if (kindOf(kept) === FOLDER) return kept.path || ''
  const address = kept.url || ''
  if (!kept.folder) return address
  return `${address.replace(/\/+$/, '')}/${kept.folder}`
}

/** What a form starts from: what is kept, without its password, which the server never sends. */
export function draftOf(kept) {
  const k = kept || {}
  return { kind: kindOf(k), path: k.path || '', url: k.url || '', user: k.user || '', password: '', folder: k.folder || '' }
}

/** What the server is sent for a draft: only what its kind of place has. */
export function request(draft) {
  if (draft.kind === FOLDER) return { kind: FOLDER, path: draft.path.trim() }
  return { kind: SHARE, url: draft.url.trim(), user: draft.user.trim(), password: draft.password, folder: draft.folder.trim() }
}

/** What is said once a place has been tried and kept. `got` is the server's answer. */
export function savedLine(got) {
  if (kindOf(got) === FOLDER) return 'Saved. A test file was written to the folder and removed.'
  if (got && got.whole) {
    return 'Saved. The share took a test file. It does not take a file in parts, so a download that is interrupted there begins again.'
  }
  return 'Saved. The share answered and took a test file.'
}
