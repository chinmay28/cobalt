package io.cobalt.tv

import io.cobalt.stalker.MacAddress

/** The MAC keypad's arithmetic: twelve hex digits, shown in pairs. */
object MacEntry {
    const val LENGTH = 12
    val KEYS = "0123456789ABCDEF".toList()
    private val PREFIX = MacAddress.MAG_PREFIX.replace(":", "")

    /** The hex digits in what was typed, upper case, at most twelve. */
    fun digitsOf(text: String): String = text.uppercase().filter { it in KEYS }.take(LENGTH)

    fun append(digits: String, key: Char): String =
        if (digits.length >= LENGTH || key.uppercaseChar() !in KEYS) digits else digits + key.uppercaseChar()

    /** The MAG prefix in front, keeping whatever was typed after it. */
    fun withPrefix(digits: String): String = (PREFIX + digits.drop(PREFIX.length)).take(LENGTH)

    /** Six two-character boxes; unfilled characters are blank. */
    fun boxes(digits: String): List<String> = (0 until 6).map { digits.drop(it * 2).take(2) }

    /** "00:1A:79:…" with what is there so far. */
    fun format(digits: String): String = digits.chunked(2).joinToString(":")
}
