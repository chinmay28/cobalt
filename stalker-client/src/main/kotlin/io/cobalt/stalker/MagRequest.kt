package io.cobalt.stalker

import java.net.URLEncoder

/**
 * The shape of every request: who we say we are (headers) and the query a
 * portal's API takes. Pure functions, so they are tested on their own.
 */
public object MagRequest {

    public const val USER_AGENT: String =
        "Mozilla/5.0 (QtEmbedded; U; Linux; C) AppleWebKit/533.3 (KHTML, like Gecko) " +
            "MAG200 stbapp ver: 2 rev: 250 Safari/533.3"

    /** Headers for an API call. [token] is null before the handshake. */
    public fun headers(identity: DeviceIdentity, base: String, token: String?): Map<String, String> =
        buildMap {
            put("User-Agent", USER_AGENT)
            put("X-User-Agent", "Model: ${identity.model}; Link: WiFi")
            put("Cookie", cookie(identity))
            put("Referer", "$base/c/")
            if (token != null) put("Authorization", "Bearer $token")
        }

    /**
     * Headers the stream server may check too: the box's User-Agent and
     * cookie, never the API token.
     */
    public fun streamHeaders(identity: DeviceIdentity): Map<String, String> = mapOf(
        "User-Agent" to USER_AGENT,
        "Cookie" to cookie(identity),
    )

    public fun cookie(identity: DeviceIdentity): String =
        "mac=${encode(identity.mac.value)}; stb_lang=${encode(identity.language)}; " +
            "timezone=${encode(identity.timezone)}"

    /** The endpoint with [params], each value URL-encoded, and `JsHttpRequest=1-xml`. */
    public fun url(endpoint: String, params: List<Pair<String, String>>): String {
        val query = (params + ("JsHttpRequest" to "1-xml"))
            .joinToString("&") { (k, v) -> "${encode(k)}=${encode(v)}" }
        val sep = if ('?' in endpoint) '&' else '?'
        return "$endpoint$sep$query"
    }

    internal fun encode(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
}
