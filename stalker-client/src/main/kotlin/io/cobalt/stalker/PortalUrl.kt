package io.cobalt.stalker

import java.net.URI
import java.net.URISyntaxException

/**
 * What people paste as a portal address, made into something to call.
 *
 * Users paste many shapes — `http://host:8080/c/`,
 * `http://host/stalker_portal/c/`, a bare host — and all of them name the same
 * portal.
 */
public object PortalUrl {

    private val SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://")

    /**
     * The portal's base: scheme added if missing (http, as portals mostly
     * are), query and fragment dropped, and a trailing `/c/` and slashes
     * stripped. Null when there is no host to talk to or the scheme is not
     * http(s).
     */
    public fun normalize(raw: String): String? {
        var text = raw.trim()
        if (text.isEmpty()) return null
        if (!SCHEME.containsMatchIn(text)) text = "http://$text"
        val uri = try {
            URI(text)
        } catch (e: URISyntaxException) {
            return null
        }
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host?.takeIf { it.isNotEmpty() } ?: return null
        var path = (uri.rawPath ?: "").trimEnd('/')
        if (path.endsWith("/c")) path = path.removeSuffix("/c").trimEnd('/')
        val port = if (uri.port == -1) "" else ":${uri.port}"
        return "$scheme://$host$port$path"
    }

    /**
     * The endpoints to try, in order. A base that already names a `.php`
     * endpoint is tried as it stands first.
     */
    public fun candidates(base: String): List<String> {
        val own = if (base.endsWith(".php")) listOf(base) else emptyList()
        val root = if (base.endsWith(".php")) base.substringBeforeLast('/') else base
        return (
            own + listOf(
                "$root/portal.php",
                "$root/stalker_portal/server/load.php",
                "$root/server/load.php",
            )
            ).distinct()
    }

    /**
     * The base an endpoint belongs to: what the Referer is built from. A
     * `stalker_portal` endpoint keeps that segment, as a MAG's Referer does
     * (`http://host/stalker_portal/c/`).
     */
    public fun baseOf(endpoint: String): String = endpoint
        .removeSuffix("/portal.php")
        .removeSuffix("/server/load.php")

    /** True when the portal is spoken to in the clear. */
    public fun isCleartext(base: String): Boolean = base.startsWith("http://")
}
