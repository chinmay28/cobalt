package io.cobalt.vps

import io.cobalt.stalker.Channel
import io.cobalt.stalker.OkHttpTransport
import io.cobalt.stalker.PortalConfig
import io.cobalt.stalker.Redact
import io.cobalt.stalker.StalkerPortal
import io.cobalt.stalker.Stream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/** A portal to try the VPS with, and what the person calls it. */
public data class Named(val name: String, val config: PortalConfig)

/** Finds out whether portals work by a way out. */
internal object Provider {
    /** Any one channel may be off the air: this many are tried before the streams are taken not to work. */
    private const val CHANNELS = 4

    /** Logs in to [portal] by [client]; with [streams], also has a channel's stream begin. Why it did not work, or null. */
    suspend fun trial(client: OkHttpClient, portal: Named, streams: Boolean): String? {
        // The portal's own idea of a session is used up by this and let go.
        val session = StalkerPortal(portal.config, OkHttpTransport(client))
        val done = withTimeoutOrNull(90_000) {
            runCatching {
                session.open().getOrThrow()
                if (streams) someStream(client, session)
            }
        } ?: return "it took too long to answer"
        return done.exceptionOrNull()?.let { if (it is kotlinx.coroutines.CancellationException) throw it else Redact.text(it.message ?: it.toString()) }
    }

    private suspend fun someStream(client: OkHttpClient, session: StalkerPortal) {
        val channels: List<Channel> = session.channels().getOrThrow()
        if (channels.isEmpty()) return // Films alone, perhaps: the login is all there is to go by.
        val n = minOf(CHANNELS, channels.size)
        var last: Throwable? = null
        for (i in 0 until n) {
            // Spread over the list: a whole category can be off the air.
            val tried = runCatching { begins(client, session.streamUrl(channels[i * channels.size / n]).getOrThrow()) }
            if (tried.isSuccess) return
            last = tried.exceptionOrNull()
            if (last is kotlinx.coroutines.CancellationException) throw last
        }
        throw last!!
    }

    private suspend fun begins(client: OkHttpClient, stream: Stream) = runInterruptible(Dispatchers.IO) {
        val request = Request.Builder().url(stream.url).apply { stream.headers.forEach { (k, v) -> header(k, v) } }.build()
        client.newBuilder().readTimeout(20, TimeUnit.SECONDS).build().newCall(request).execute().use { r ->
            if (!r.isSuccessful) throw IOException("the stream server answered HTTP ${r.code}")
            if (r.body?.source()?.request(1) != true) throw IOException("the stream server sent nothing")
        }
    }
}
