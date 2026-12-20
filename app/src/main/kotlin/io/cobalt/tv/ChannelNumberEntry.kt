package io.cobalt.tv

/**
 * Number keys typed on the remote, gathered into a channel number. A
 * number is complete at [maxDigits] digits, or when the caller decides the
 * pause after the last key was long enough.
 */
class ChannelNumberEntry(private val maxDigits: Int = 4) {
    init {
        require(maxDigits > 0) { "maxDigits must be positive" }
    }

    var digits: String = ""
        private set

    val isEmpty: Boolean get() = digits.isEmpty()

    /** Adds [digit] (0–9). Returns true when the number is now complete. */
    fun push(digit: Int): Boolean {
        require(digit in 0..9) { "not a digit: $digit" }
        if (digits.length >= maxDigits) digits = ""
        // A leading zero is no number on a channel list.
        if (digits.isEmpty() && digit == 0) return false
        digits += digit
        return digits.length >= maxDigits
    }

    /** The number typed so far, cleared. Null if nothing was typed. */
    fun take(): Int? = digits.toIntOrNull().also { digits = "" }

    fun clear() {
        digits = ""
    }
}
