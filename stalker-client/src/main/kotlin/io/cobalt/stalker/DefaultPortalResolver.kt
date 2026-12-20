package io.cobalt.stalker

import java.io.IOException

/**
 * Finds the endpoint by asking each candidate for a handshake, in order
 * ([PortalUrl.candidates]). A config that already carries a resolved endpoint
 * is trusted without a call.
 *
 * Fails with [PortalError.PortalNotFound] when no candidate hands out a token,
 * unless every candidate failed for want of a network, which is
 * [PortalError.Network]: "check your connection", not "check the address".
 */
public class DefaultPortalResolver(private val http: HttpClient) : PortalResolver {

    override suspend fun resolve(config: PortalConfig): Result<ResolvedPortal> = portalResult {
        val base = PortalUrl.normalize(config.url) ?: fail(PortalError.PortalNotFound)
        config.resolvedEndpoint?.let { return@portalResult ResolvedPortal(PortalUrl.baseOf(it), it) }

        var networkError: IOException? = null
        var anyAnswer = false
        for (endpoint in PortalUrl.candidates(base)) {
            val portalBase = PortalUrl.baseOf(endpoint)
            val url = MagRequest.url(endpoint, Handshake.params)
            val response = try {
                http.get(url, MagRequest.headers(config.identity, portalBase, token = null))
            } catch (e: IOException) {
                networkError = e
                continue
            }
            anyAnswer = true
            val ok = runCatching { Handshake.read(response) }.isSuccess
            if (ok) return@portalResult ResolvedPortal(portalBase, endpoint)
        }
        val error = networkError
        if (!anyAnswer && error != null) fail(PortalError.Network(error))
        fail(PortalError.PortalNotFound)
    }
}

/** The handshake, shared by discovery and login. */
internal object Handshake {
    val params = listOf("type" to "stb", "action" to "handshake", "token" to "", "prehash" to "0")

    fun read(response: HttpResponse): Parse.Handshake =
        when (val reply = readReply(response.code, response.body)) {
            is Reply.Payload -> Parse.handshake(reply.js)
            Reply.Unauthorized -> fail(PortalError.Http(response.code.takeIf { it != 200 } ?: 401))
        }
}
