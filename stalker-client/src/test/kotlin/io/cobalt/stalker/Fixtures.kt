package io.cobalt.stalker

import java.io.IOException
import java.net.URI
import java.net.URLDecoder
import java.util.concurrent.CopyOnWriteArrayList

internal fun fixture(name: String): String =
    requireNotNull(Fixtures::class.java.getResource("/fixtures/$name")) { "no fixture $name" }.readText()

internal object Fixtures {
    val mac = MacAddress.parse("00:1A:79:00:00:01")!!
    val identity = DeviceIdentity(mac = mac, timezone = "Europe/London", serial = "SN123")
}

/** The query of [url] as a map, decoded. */
internal fun queryOf(url: String): Map<String, String> =
    URI(url).rawQuery.orEmpty().split('&').filter { it.isNotEmpty() }.associate {
        val (k, v) = (it.split('=', limit = 2) + "").let { p -> p[0] to p[1] }
        URLDecoder.decode(k, "UTF-8") to URLDecoder.decode(v, "UTF-8")
    }

internal data class Seen(val url: String, val headers: Map<String, String>) {
    val query: Map<String, String> get() = queryOf(url)
    val action: String? get() = query["action"]
    val path: String get() = URI(url).path
}

/**
 * A portal in a test: answers each call by its `action`, through [route],
 * and remembers every call it was sent.
 */
internal class FakePortal(
    var route: suspend (Seen) -> HttpResponse = { defaultRoute(it) },
) : HttpClient {
    val seen = CopyOnWriteArrayList<Seen>()

    fun actions(): List<String?> = seen.map { it.action }

    override suspend fun get(url: String, headers: Map<String, String>): HttpResponse {
        val call = Seen(url, headers)
        seen += call
        return route(call)
    }

    companion object {
        fun ok(name: String) = HttpResponse(200, fixture(name))

        val defaultRoute: suspend (Seen) -> HttpResponse = { call ->
            when (call.action) {
                "handshake" -> ok("handshake.json")
                "get_profile" -> ok("profile_ok.json")
                "get_genres" -> ok("genres.json")
                "get_all_channels" -> ok("all_channels.json")
                "create_link" -> ok("create_link.json")
                "get_short_epg" -> ok("short_epg.json")
                "get_events" -> ok("watchdog.json")
                else -> throw IOException("unexpected ${call.action}")
            }
        }
    }
}
