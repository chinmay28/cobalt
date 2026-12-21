/**
 * Number keys typed on the remote, gathered into a channel number. A number
 * is complete at `maxDigits` digits, or when the caller decides the pause
 * after the last key was long enough.
 */
export class ChannelNumberEntry {
  constructor(maxDigits = 4) {
    if (!(maxDigits > 0)) throw new RangeError('maxDigits must be positive')
    this.maxDigits = maxDigits
    this.digits = ''
  }

  get isEmpty() {
    return this.digits === ''
  }

  /** Adds `digit` (0–9). Returns true when the number is now complete. */
  push(digit) {
    if (!Number.isInteger(digit) || digit < 0 || digit > 9) throw new RangeError(`not a digit: ${digit}`)
    if (this.digits.length >= this.maxDigits) this.digits = ''
    // A leading zero is no number on a channel list.
    if (this.digits === '' && digit === 0) return false
    this.digits += digit
    return this.digits.length >= this.maxDigits
  }

  /** The number typed so far, cleared. Null if nothing was typed. */
  take() {
    const n = this.digits === '' ? null : Number(this.digits)
    this.digits = ''
    return n
  }

  clear() {
    this.digits = ''
  }
}
