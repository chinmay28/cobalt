package io.cobalt.tv.browse

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import kotlin.math.roundToInt

/** A still is this wide at most: enough for a tile, two across a phone. The web app's is the same. */
const val FRAME_WIDTH = 320

/** How big to keep a still. */
data class FrameSize(val width: Int, val height: Int)

/**
 * The size to keep a still at, for a picture [width] by [height]: no wider
 * than [max], the same shape, never enlarged. Null when there is no picture.
 */
fun frameSize(width: Int, height: Int, max: Int = FRAME_WIDTH): FrameSize? = when {
    width <= 0 || height <= 0 -> null
    width <= max -> FrameSize(width, height)
    else -> FrameSize(max, (height.toDouble() * max / width).roundToInt().coerceAtLeast(1))
}

/**
 * Whether a picture is nothing but black: what a player hands over before
 * it has drawn, or for a stream it will not let be copied. [argb] is a pixel
 * to an Int. A black still is not worth keeping over an older one.
 */
fun blank(argb: IntArray): Boolean = argb.none { pixel ->
    (pixel shr 16 and 0xFF) > 24 || (pixel shr 8 and 0xFF) > 24 || (pixel and 0xFF) > 24
}

/**
 * Which channel's still stands for each category: the channel watched last
 * in it that has one. [recent] is channel ids, the one watched last first;
 * [has] says whether a still is kept for a channel; [listsOf] gives the ids
 * of the categories a channel is in (none, for a channel that has gone).
 * A category nobody has watched anything in is not in the answer.
 */
fun covers(recent: List<String>, has: (String) -> Boolean, listsOf: (String) -> List<String>): Map<String, String> {
    val found = LinkedHashMap<String, String>()
    for (id in recent) {
        if (!has(id)) continue
        for (list in listsOf(id)) found.getOrPut(list) { id }
    }
    return found
}

/** A still of a channel: the JPEG, and when it was kept (which tells one still of a channel from the next). */
data class Still(val file: File, val kept: Long)

/**
 * The stills kept of each portal's channels, as JPEG files under [dir], a
 * directory to a portal. At most [limit] to a portal: the one kept longest
 * ago goes first. Kept on the device: they are pictures of what this screen
 * showed.
 *
 * - A file that cannot be written is a still not kept; nothing is thrown.
 * - Safe to call from any thread; [keep] and [forget] touch the disk.
 */
class FrameStore(private val dir: File, private val limit: Int = 40, private val clock: () -> Long = System::currentTimeMillis) {
    private val flows = HashMap<String, MutableStateFlow<Map<String, Still>>>()

    private fun flow(profileId: String): MutableStateFlow<Map<String, Still>> = synchronized(flows) {
        flows.getOrPut(profileId) { MutableStateFlow(read(profileId)) }
    }

    /** The stills of [profileId]'s channels, by channel id. */
    fun stills(profileId: String): StateFlow<Map<String, Still>> = flow(profileId).asStateFlow()

    /** Keeps [jpeg] as the still of [channelId]. Says whether it was kept. */
    fun keep(profileId: String, channelId: String, jpeg: ByteArray): Boolean {
        if (profileId.isEmpty() || channelId.isEmpty() || jpeg.isEmpty()) return false
        synchronized(flows) {
            val flow = flow(profileId)
            val file = file(profileId, channelId)
            val kept = try {
                file.parentFile?.mkdirs()
                val part = File(file.path + ".part")
                part.writeBytes(jpeg)
                if (!part.renameTo(file)) {
                    part.delete()
                    return false
                }
                // Never the same moment twice for a channel: the moment is how a new still is told from the old.
                maxOf(clock(), (flow.value[channelId]?.kept ?: 0) + 1).also { file.setLastModified(it) }
            } catch (_: java.io.IOException) {
                return false
            } catch (_: SecurityException) {
                return false
            }
            val all = flow.value + (channelId to Still(file, kept))
            val gone = all.entries.sortedByDescending { it.value.kept }.drop(limit.coerceAtLeast(1))
            gone.forEach { it.value.file.delete() }
            flow.value = all - gone.map { it.key }.toSet()
            return true
        }
    }

    /** Forgets the stills of [profileId]: the portal has been removed. */
    fun forget(profileId: String) {
        synchronized(flows) {
            File(dir, name(profileId)).deleteRecursively()
            flows[profileId]?.value = emptyMap()
        }
    }

    private fun file(profileId: String, channelId: String) = File(File(dir, name(profileId)), name(channelId) + ".jpg")

    private fun read(profileId: String): Map<String, Still> =
        File(dir, name(profileId)).listFiles().orEmpty()
            .filter { it.name.endsWith(".jpg") }
            .mapNotNull { file -> id(file.name.removeSuffix(".jpg"))?.let { it to Still(file, file.lastModified()) } }
            .toMap()

    private companion object {
        /** An id as a file's name: its bytes in hex, as ids are whatever a portal says they are. */
        fun name(id: String): String = id.toByteArray().joinToString("") { "%02x".format(it) }

        fun id(name: String): String? =
            if (name.isEmpty() || name.length % 2 != 0) null
            else runCatching { String(ByteArray(name.length / 2) { name.substring(it * 2, it * 2 + 2).toInt(16).toByte() }) }.getOrNull()
    }
}
