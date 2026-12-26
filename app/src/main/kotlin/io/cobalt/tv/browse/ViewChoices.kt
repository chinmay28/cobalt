package io.cobalt.tv.browse

/**
 * How the user last chose to look at a screen that can be set out two ways,
 * kept on the device. A choice never made is null, and the screen picks what
 * suits the device.
 */
class ViewChoices(private val store: KeyValue) {

    /** The guide as every channel against the clock (true), or one channel's day (false). */
    var guideGrid: Boolean?
        get() = read(GUIDE)
        set(value) = write(GUIDE, value)

    /** The library's titles as a wall of posters (true), or a list (false). */
    var posterWall: Boolean?
        get() = read(LIBRARY)
        set(value) = write(LIBRARY, value)

    /** A phone's channels as tiles (true), or a list (false). */
    var channelTiles: Boolean?
        get() = read(CHANNELS)
        set(value) = write(CHANNELS, value)

    private fun read(key: String): Boolean? = when (store.get(key)) {
        "1" -> true
        "0" -> false
        else -> null
    }

    private fun write(key: String, value: Boolean?) =
        store.put(key, when (value) {
            true -> "1"
            false -> "0"
            null -> null
        })

    private companion object {
        const val GUIDE = "view/guide"
        const val LIBRARY = "view/library"
        const val CHANNELS = "view/channels"
    }
}
