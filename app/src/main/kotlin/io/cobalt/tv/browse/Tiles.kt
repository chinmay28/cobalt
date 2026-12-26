package io.cobalt.tv.browse

/**
 * A phone's walls of tiles: what a category's tile shows where it has no
 * picture of its own. The rules are the web app's too (js/tiles.js), so a
 * category is the same colour in both.
 */
object Tiles {
    /** How many colours the tiles of categories are tinted with. */
    const val TINTS = 8

    /**
     * Which of the [TINTS] colours a category's tile takes: 0 until [TINTS],
     * the same for the same [title] wherever it is listed. The title is
     * hashed as Java hashes a string, over its UTF-16 units, read unsigned.
     */
    fun tint(title: String): Int {
        var hash = 0
        for (unit in title.trim()) hash = hash * 31 + unit.code
        return ((hash.toLong() and 0xFFFFFFFFL) % TINTS).toInt()
    }

    /**
     * One or two characters to stand for [title]: the first letters of its
     * first two words ("World News" is WN), or the first two of its only
     * word ("Sport" is Sp). Marks and symbols are passed over
     * ("★ Favourites" is Fa); a title with no letter or digit in it gives
     * nothing.
     */
    fun monogram(title: String): String {
        val words = title.split(SPACE).map { word -> word.codePoints().toArray().filter(::lettered) }.filter { it.isNotEmpty() }
        fun text(codePoint: Int) = String(Character.toChars(codePoint))
        return when {
            words.isEmpty() -> ""
            words.size == 1 -> text(words[0][0]).uppercase() + words[0].getOrNull(1)?.let(::text)?.lowercase().orEmpty()
            else -> (text(words[0][0]) + text(words[1][0])).uppercase()
        }
    }

    /** A letter or a number of any script, as `\p{L}` and `\p{N}` have them. */
    private fun lettered(codePoint: Int): Boolean = Character.isLetter(codePoint) || when (Character.getType(codePoint).toByte()) {
        Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER -> true
        else -> false
    }

    private val SPACE = Regex("(?U)\\s+")
}

/** The two levels of a phone's list with categories: the wall of them, or what one opens into. */
enum class BrowseLevel {
    WALL, LIST;

    companion object {
        /**
         * The level a portal's live TV opens on: the list it was left on
         * ([remembered], a category's id), or with none remembered the wall
         * of categories to choose one from.
         */
        fun startsOn(remembered: String?): BrowseLevel = if (remembered.isNullOrEmpty()) WALL else LIST
    }
}

/**
 * Whether channels are shown as tiles: on a phone they are, unless a list was
 * chosen ([choice] is null for never chosen); a TV keeps its list, with the
 * picture beside it.
 */
fun channelTiles(choice: Boolean?, phone: Boolean): Boolean = phone && choice != false
