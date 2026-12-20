package io.cobalt.player

/** How a live link is to be read: Media3 needs telling which. */
public enum class StreamKind {
    HLS,

    /** Anything else: MPEG-TS over HTTP mostly. */
    PROGRESSIVE,
    ;

    public companion object {
        /** HLS when the path ends `.m3u8`, or the query asks for m3u8; otherwise progressive. */
        public fun of(url: String): StreamKind {
            val path = url.substringBefore('#').substringBefore('?').lowercase()
            val query = url.substringBefore('#').substringAfter('?', "").lowercase()
            return when {
                path.endsWith(".m3u8") || path.endsWith(".m3u") -> HLS
                Regex("(^|&)(extension|type|format)=m3u8?(&|$)").containsMatchIn(query) -> HLS
                else -> PROGRESSIVE
            }
        }
    }
}
