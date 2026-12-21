// A MAC address as it is keyed in: six pairs of hex digits, the colons put
// in for the person typing.

const HEX = /[0-9A-F]/

/** The prefix every MAG box's address begins with, as portals expect. */
export const MAG_PREFIX = '00:1A:79:'

/**
 * Whatever was typed or pasted, as a MAC address so far: its hex digits,
 * upper case, in pairs with colons between, twelve at most. A colon follows
 * a finished pair only while more is to come.
 */
export function formatMac(text) {
  const digits = [...String(text).toUpperCase()].filter((c) => HEX.test(c)).slice(0, 12)
  const pairs = []
  for (let i = 0; i < digits.length; i += 2) pairs.push(digits.slice(i, i + 2).join(''))
  let out = pairs.join(':')
  if (digits.length > 0 && digits.length < 12 && digits.length % 2 === 0) out += ':'
  return out
}

/** `mac` with one more key of a hex keypad. A key that is not a hex digit, or a thirteenth, changes nothing. */
export function pushHex(mac, key) {
  const k = String(key).toUpperCase()
  return k.length === 1 && HEX.test(k) ? formatMac(mac + k) : formatMac(mac)
}

/** `mac` with its last digit rubbed out, and the colon before it if that leaves one dangling. */
export function rubOut(mac) {
  const digits = [...formatMac(mac)].filter((c) => HEX.test(c))
  digits.pop()
  return formatMac(digits.join(''))
}

/** Whether all twelve digits are there. */
export const isWholeMac = (mac) => /^([0-9A-F]{2}:){5}[0-9A-F]{2}$/.test(formatMac(mac)) && formatMac(mac).length === 17
