package io.cobalt.transfers

import io.cobalt.stalker.Stream
import io.cobalt.stalker.forOneTitle
import okhttp3.OkHttpClient
import java.io.IOException

/**
 * What a link gives, found without taking it: how long it is if the server
 * says, whether it is a playlist of segments, and what kind of file.
 */
public data class Probed(val bytes: Long?, val hls: Boolean, val extension: String?)

/** Looks at a link before anything is saved from it: for the size shown, and the file's name. */
public class SourceProbe(private val http: OkHttpClient) {

    /**
     * Opens [stream], reads its headers and first few bytes, and hangs up.
     * Throws [IOException] if the server does not answer or refuses.
     */
    public suspend fun probe(stream: Stream): Probed {
        val sniffed = Fetch(http.forOneTitle()).sniff(stream.url, stream.headers, at = 0)
        val open = sniffed.open ?: return Probed(bytes = null, hls = true, extension = "ts")
        try {
            val extension = extensionOf(stream.url) ?: extensionOf(open.url) ?: TYPES[
                open.header("Content-Type").orEmpty().substringBefore(';').trim().lowercase(),
            ]
            return Probed(open.total, hls = false, extension = extension)
        } finally {
            open.close()
        }
    }

    private fun extensionOf(url: String): String? = url.substringBefore('?').substringBefore('#')
        .substringAfterLast('/').substringAfterLast('.', "").lowercase().takeIf { it in KNOWN }

    private companion object {
        val KNOWN = setOf("mkv", "mp4", "m4v", "avi", "ts", "mov", "mpg", "mpeg", "wmv", "flv", "webm", "mp3", "m4a", "flac")
        val TYPES = mapOf(
            "video/mp4" to "mp4",
            "video/x-matroska" to "mkv",
            "video/mp2t" to "ts",
            "video/x-msvideo" to "avi",
            "video/quicktime" to "mov",
            "video/webm" to "webm",
            "video/mpeg" to "mpg",
            "audio/mpeg" to "mp3",
        )
    }
}
