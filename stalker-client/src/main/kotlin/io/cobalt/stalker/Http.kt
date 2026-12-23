package io.cobalt.stalker

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

public data class HttpResponse(val code: Int, val body: String)

/**
 * The network, as the protocol needs it: one GET. Tests substitute their own.
 *
 * Implementations throw [IOException] when no response arrives at all, and
 * return any response that does — whatever its status.
 */
public fun interface HttpClient {
    public suspend fun get(url: String, headers: Map<String, String>): HttpResponse
}

/** [HttpClient] on OkHttp. Cancelling the coroutine cancels the call. */
public class OkHttpTransport(
    private val client: OkHttpClient = defaultClient(),
) : HttpClient {

    override suspend fun get(url: String, headers: Map<String, String>): HttpResponse {
        val request = Request.Builder().url(url).apply {
            headers.forEach { (name, value) -> header(name, value) }
        }.build()
        val call = client.newCall(request)
        return suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = try {
                        response.use { HttpResponse(it.code, it.body?.string().orEmpty()) }
                    } catch (e: IOException) {
                        if (cont.isActive) cont.resumeWithException(e)
                        return
                    }
                    cont.resume(result)
                }
            })
        }
    }

    public companion object {
        public fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }
}

/**
 * This client, with connections that are its own: for one title and no other.
 *
 * Some stream servers settle what a connection is for by the first thing
 * asked on it, and answer whatever is asked on it next with the same again.
 * A client that keeps its connections, as OkHttp does, then plays the first
 * film for every film after it. So nothing opened for one title is used for
 * another; within a title they are kept, for its many segments.
 */
public fun OkHttpClient.forOneTitle(): OkHttpClient = newBuilder().connectionPool(ConnectionPool()).build()
