// What each failure means to someone holding a remote: a headline and a
// sentence or two. The wording is the Android app's.

const cut = (text, n) => String(text || '').slice(0, n)

/**
 * The message for an ApiError: `{ title, body }`. `host` is the portal's
 * address, where one is known, for the messages that name it.
 */
export function problem(error, host) {
  const code = (error && error.code) || ''
  switch (code) {
    case 'PORTAL_PORTAL_NOT_FOUND':
      return {
        title: 'No portal at this address',
        body: `Nothing at ${host || 'this address'} answered as a Stalker portal. Check the address your provider gave you — it usually ends in /c/.`,
      }
    case 'PORTAL_MAC_NOT_REGISTERED':
      return {
        title: 'This MAC address isn\u2019t registered',
        body: 'The portal turned away the box below. Ask your provider to register this exact MAC address, or correct it in the portal\u2019s settings.',
      }
    case 'PORTAL_ACCOUNT_EXPIRED':
      return {
        title: 'Your subscription has expired',
        body: 'The portal says this account has expired. Renew it with your provider, then try again.',
      }
    case 'PORTAL_DEVICE_MISMATCH':
      return {
        title: 'This MAC is registered to another box',
        body: `The portal knows this MAC but not this box\u2019s IDs (it said: \u201c${cut(error.detail, 80)}\u201d). Enter the serial number, device IDs and signature it was registered with, from the box or app that works. In STBEmu: Settings \u2192 Profiles \u2192 STB Configuration.`,
      }
    case 'VPS_UNREACHABLE':
      return { title: 'Can\u2019t reach the VPS', body: 'Nothing answered SSH at that address and port. Check both, that the VPS is on, and that its firewall lets SSH in.' }
    case 'VPS_KEY_REFUSED':
      return { title: 'The VPS doesn\u2019t know the key', body: 'Add the public key to ~/.ssh/authorized_keys of the user you gave, then try again. After a setup that worked the key is taken out again, so to upgrade it has to be added once more.' }
    case 'VPS_HOST_CHANGED':
      return { title: 'This is not the same VPS', body: 'The machine at that address shows another key than the one you agreed to. If you reinstalled the VPS, forget it here and set it up again. If you did not, something may be pretending to be it.' }
    case 'VPS_NOT_TRUSTED':
      return { title: 'Stopped', body: 'The VPS was not agreed to. Nothing was changed on it.' }
    case 'VPS_NO_ROOT':
      return { title: 'That user can\u2019t install anything', body: 'Setting up needs root, or a user who can use sudo without a password. Use root, or allow that user.' }
    case 'VPS_NO_SYSTEMD':
      return { title: 'This VPS has no systemd', body: 'Cobalt TV runs there as a systemd service. Use a VPS with Debian or Ubuntu.' }
    case 'VPS_NO_CURL':
      return { title: 'Something is missing on the VPS', body: 'It has no apt, and curl or tar is not installed. Use a VPS with Debian or Ubuntu, or install them by hand.' }
    case 'VPS_NO_FORWARDING':
      return { title: 'The VPS won\u2019t carry connections', body: 'Its SSH server has AllowTcpForwarding switched off. Switch it on in /etc/ssh/sshd_config, restart ssh, and try again.' }
    case 'VPS_PROVIDER_BLOCKED':
      return { title: 'Your portal doesn\u2019t answer this VPS', body: `Your provider may be turning away addresses like this one, as some do for hosting companies. Nothing was installed. Stop anything that is playing and try again, or try a VPS somewhere else.${error.detail ? ` (${cut(error.detail, 160)})` : ''}` }
    case 'VPS_PORTAL_FAILED':
      return { title: 'Your portal isn\u2019t answering', body: `It worked neither from the VPS nor from home, so there is nothing to tell the two apart by. Nothing was installed. See that a channel plays here first, then stop it and try again.${error.detail ? ` (${cut(error.detail, 160)})` : ''}` }
    case 'VPS_INSTALL_FAILED':
      return { title: 'Cobalt TV could not be installed on the VPS', body: `It said: ${cut(error.detail || 'nothing', 400)}` }
    case 'VPS_SETTINGS_FAILED':
      return { title: 'Your settings could not be copied', body: `Cobalt TV is on the VPS, and did not take them. It said: ${cut(error.detail || 'nothing', 200)}` }
    case 'VPS_TUNNEL_FAILED':
      return { title: 'The tunnel did not come up', body: `If the VPS lets only some users in (AllowUsers in /etc/ssh/sshd_config), add cobalt-tunnel to them. It said: ${cut(error.detail || 'nothing', 200)}` }
    case 'VPS_VERIFY_FAILED':
      return { title: 'It could not be seen to work', body: `So it was switched back, and your portal is reached straight from home as before. It said: ${cut(error.detail || 'nothing', 200)}` }
    case 'VPS_CANCELLED':
      return { title: 'Stopped', body: 'Your portal is reached the way it was before. What was already done on the VPS is still there; setting up again carries on from it.' }
    case 'VPS_NOT_ALLOWED':
      return { title: 'Only the primary client can switch it off', body: 'Reaching your portals straight from here is for the primary client, or for a client the primary allows. Become the primary under “Clients and restrictions”, or ask whoever is.' }
    case 'PRIMARY_HELD':
      return { title: 'Another client is the primary', body: 'It has watched something this week. Its place can be taken once it has watched nothing for a week.' }
    case 'NOT_PRIMARY':
      return { title: 'Only the primary client can do that', body: 'This client is not the primary any more. Go back to see how things stand.' }
    case 'NO_SUCH_CLIENT':
      return { title: 'The VPS does not know this client', body: 'It may have been removed there. Go back and open this again.' }
    case 'INVALID_POLICY':
      return { title: 'Give the policy a name', body: 'It is what you will pick it by.' }
    case 'CONTROL_UNREACHABLE':
      return { title: 'Can\u2019t reach the VPS just now', body: 'Clients, policies and what was watched are kept on the VPS. The proxy has to be on and its tunnel up to see or change them. What this client was last told still holds.' }
    case 'VPS_ON':
      return { title: 'The proxy is on', body: 'Switch it off before you change to another VPS.' }
    case 'VPS_BUSY':
      return { title: 'Setup is under way', body: 'Wait for it to finish, or stop it first.' }
    case 'VPS_INVALID':
      return { title: 'Check what you typed', body: 'That is not a machine to sign in to.' }
    case 'SAND_NOT_SET':
      return { title: 'Nowhere to save to yet', body: 'Choose where to save in Settings first: a share on your network, or a folder on the Cobalt server.' }
    case 'SAND_UNREACHABLE':
      return { title: 'Can\u2019t reach the share', body: 'The Cobalt server could not get through to that address. Check it, and that the share is on and on the same network as the server.' }
    case 'SAND_AUTH':
      return { title: 'The share turned the password away', body: 'Check the user name and the password of the share.' }
    case 'SAND_FORBIDDEN':
      return { title: 'Nothing can be written there', body: 'The folder is not there and could not be made, or may not be written to. Choose another, or change who may write to it: on a share its user, on the server the user Cobalt TV runs as.' }
    case 'SAND_NOT_DAV':
      return { title: 'That is not a WebDAV share', body: 'Something answered at that address, but not as a share. On SAND the address looks like http://sand.local:8080/dav/; a NAS shows its own where WebDAV is turned on.' }
    case 'SAND_FULL':
      return { title: 'There is no room left', body: 'Where this is being saved is full. Make some room, then try again.' }
    case 'SAND_FAILED':
      return { title: 'It could not be saved there', body: `It said: ${cut(error.detail || error.message || '', 120)}` }
    case 'PORTAL_NOT_OFFERED':
      return { title: 'Nothing here on this portal', body: 'The portal took this box but sent nothing back for this.' }
    case 'PORTAL_NO_STREAM':
      return {
        title: 'Nothing to play here right now',
        body: `The portal has no stream for this at the moment${error.detail ? ` (it said \u201c${cut(error.detail, 40)}\u201d)` : ''}. It may be off air or not in your package. Try again in a moment, or pick another.`,
      }
    case 'PORTAL_TOO_MANY_CONNECTIONS':
      return {
        title: 'Too many screens',
        body: 'This account is already streaming on as many devices as it allows. Stop playback on another one and try again.',
      }
    case 'PORTAL_HTTP':
      return {
        title: 'The portal answered with an error',
        body: `It replied HTTP ${error.status || '?'}. It may be down for a while; try again later.`,
      }
    case 'PORTAL_NETWORK':
      return {
        title: 'Can\u2019t reach the portal',
        body: 'The Cobalt server could not get through to it. Check the server\u2019s network connection, then try again.',
      }
    case 'PORTAL_MALFORMED':
      return {
        title: 'The portal sent something unexpected',
        body: `Its answer could not be read${error.detail ? ` (${cut(error.detail, 80)})` : ''}. It may not be a Stalker portal.`,
      }
    case 'STREAM_REFUSED':
      return {
        title: 'The stream was turned down',
        body: `The portal gave a link, and the server behind it replied HTTP ${error.status || '?'}. It may be off the air, or the account may be in use elsewhere.`,
      }
    case 'STREAM_UNREACHABLE':
      return {
        title: 'The stream didn\u2019t answer',
        body: 'The portal gave a link, but nothing answered at it. It may be off the air; try again in a moment.',
      }
    case 'UNREACHABLE':
      return {
        title: 'Can\u2019t reach Cobalt',
        body: 'The Cobalt server this page came from is not answering. Check that it is running and that this device is on the same network.',
      }
    case 'NO_SUCH_PROFILE':
      return { title: 'That portal is gone', body: 'It was removed, perhaps from another device. Pick another.' }
    case 'PASSWORD_REQUIRED':
      return { title: 'Password needed', body: 'This Cobalt server wants its password again.' }
    case 'WRONG_PASSWORD':
      return { title: 'That isn\u2019t the password', body: 'Try again.' }
    case 'TOO_MANY_TRIES':
      return { title: 'Too many wrong passwords', body: 'Wait a few minutes, then try again.' }
    case 'UNPLAYABLE':
      return { title: 'This won\u2019t play', body: error.message }
    default:
      return {
        title: 'Something went wrong',
        body: error && error.message ? `${error.message}.` : 'Try again.',
      }
  }
}

/**
 * Why something will not play: a channel if `live`, else a film, episode or
 * track. `error` is an ApiError from asking for the stream, or `{ player }`
 * with the player's own complaint.
 */
export function playbackProblem(error, live = true) {
  const title = live ? 'This channel won\u2019t play' : 'This won\u2019t play'
  if (error && error.player) {
    return {
      title,
      body: `${error.player}. ${live ? 'The portal may have it off the air.' : 'The portal may not have the file, or this browser may not play its format.'}`,
    }
  }
  const message = problem(error)
  const code = error && error.code
  return code === 'PORTAL_TOO_MANY_CONNECTIONS' || code === 'PORTAL_NO_STREAM' ? message : { title, body: message.body }
}

const FIELD = {
  required: 'Required',
  invalid_url: 'Not a web address — try http://portal.example.com/c/',
  invalid_mac: 'Twelve hex digits, like 00:1A:79:12:34:56',
  too_long: 'Too long',
}

/** What is wrong with a profile's field, from the server's reason for it. */
export function fieldProblem(reason) {
  return FIELD[reason] || 'Not valid'
}
