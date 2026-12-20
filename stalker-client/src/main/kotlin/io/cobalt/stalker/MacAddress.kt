package io.cobalt.stalker

/**
 * A MAC address as a portal expects it: six hex octets, upper case, colon
 * separated ("00:1A:79:12:34:56").
 *
 * The only way to get one is [parse], so a [MacAddress] in hand is always
 * valid. The provider registers the MAC on their side, so the app never makes
 * one up: [MAG_PREFIX] is offered to the user as a starting point, nothing more.
 */
@JvmInline
public value class MacAddress private constructor(public val value: String) {

    override fun toString(): String = value

    public companion object {
        /** The prefix MAG boxes ship with, and that most portals expect. */
        public const val MAG_PREFIX: String = "00:1A:79"

        private val SEPARATORS = setOf(':', '-', '.', ' ')

        /**
         * Reads what a user typed: any case, with `:`, `-`, `.` or spaces
         * between digits, or none. Returns null for anything that is not
         * exactly six octets.
         */
        public fun parse(raw: String): MacAddress? {
            val hex = StringBuilder(12)
            for (c in raw.trim()) {
                when {
                    c in SEPARATORS -> continue
                    c.isHexDigit() -> hex.append(c.uppercaseChar())
                    else -> return null
                }
            }
            if (hex.length != 12) return null
            return MacAddress(hex.chunked(2).joinToString(":"))
        }

        /** True when [parse] would accept [raw]. */
        public fun isValid(raw: String): Boolean = parse(raw) != null

        private fun Char.isHexDigit(): Boolean = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'
    }
}
