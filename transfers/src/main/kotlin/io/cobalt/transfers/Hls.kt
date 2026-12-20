package io.cobalt.transfers

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** An HLS playlist, as far as saving what it lists goes. */
internal sealed interface Playlist {
    /** A list of the same thing at several qualities. */
    data class Master(val variants: List<Variant>) : Playlist {
        /** The one a recording should be: the most bits. */
        val best: Variant? get() = variants.maxByOrNull { it.bandwidth }
    }

    /**
     * A list of segments. [init] is the header every segment needs in front
     * of it, for the formats that have one. [ended] is false for a live
     * list, which grows. [encrypted] and [ranged] mark lists whose segments
     * cannot simply be joined end to end.
     */
    data class Media(
        val segments: List<Segment>,
        val init: String?,
        val targetSeconds: Double,
        val ended: Boolean,
        val encrypted: Boolean,
        val ranged: Boolean,
    ) : Playlist

    data class Variant(val url: String, val bandwidth: Long)

    data class Segment(val url: String, val sequence: Long)

    companion object {
        /** Reads [text], fetched from [url]; null if it is not a playlist. */
        fun parse(text: String, url: String): Playlist? {
            val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
            if (lines.firstOrNull()?.startsWith("#EXTM3U") != true) return null
            val base = url.toHttpUrlOrNull()
            fun resolve(ref: String): String = base?.resolve(ref)?.toString() ?: ref

            val variants = ArrayList<Variant>()
            val segments = ArrayList<Segment>()
            var sequence = 0L
            var target = 6.0
            var init: String? = null
            var ended = false
            var encrypted = false
            var ranged = false
            var bandwidth: Long? = null
            var master = false

            for (line in lines) {
                when {
                    line.startsWith("#EXT-X-STREAM-INF:") -> {
                        master = true
                        bandwidth = attribute(line, "BANDWIDTH")?.toLongOrNull() ?: 0
                    }
                    line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> sequence = line.substringAfter(':').trim().toLongOrNull() ?: 0
                    line.startsWith("#EXT-X-TARGETDURATION:") -> target = line.substringAfter(':').trim().toDoubleOrNull() ?: target
                    line.startsWith("#EXT-X-ENDLIST") -> ended = true
                    line.startsWith("#EXT-X-MAP:") -> init = attribute(line, "URI")?.let(::resolve)
                    line.startsWith("#EXT-X-KEY:") -> encrypted = attribute(line, "METHOD")?.uppercase() != "NONE"
                    line.startsWith("#EXT-X-BYTERANGE:") -> ranged = true
                    line.startsWith("#") -> Unit
                    bandwidth != null -> {
                        variants += Variant(resolve(line), bandwidth)
                        bandwidth = null
                    }
                    else -> segments += Segment(resolve(line), sequence++)
                }
            }
            return if (master) Master(variants) else Media(segments, init, target, ended, encrypted, ranged)
        }

        /** `KEY=value` or `KEY="value"` out of a tag's attribute list. */
        private fun attribute(line: String, key: String): String? {
            val found = Regex("""(?:^|[:,])\s*$key=("([^"]*)"|[^,]*)""").find(line) ?: return null
            return found.groups[2]?.value ?: found.groupValues[1].trim()
        }
    }
}
