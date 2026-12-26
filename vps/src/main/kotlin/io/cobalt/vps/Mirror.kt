package io.cobalt.vps

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.ByteString.Companion.encodeUtf8
import java.io.IOException
import java.util.concurrent.TimeUnit

/** A portal as the VPS's Cobalt keeps one, with its [id] here. */
@Serializable
public data class Mirrored(
    val id: String = "",
    val name: String,
    val portalUrl: String,
    val mac: String,
    val model: String,
    val serial: String = "",
    val deviceId: String = "",
    val deviceId2: String = "",
    val signature: String = "",
)

/** What the VPS holds of ours: a portal's id here to its id there, and what was copied last, and when. */
@Serializable
internal data class Copied(val ids: Map<String, String> = emptyMap(), val hash: String = "", val atMillis: Long = 0)

internal val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

internal fun hashOf(portals: List<Mirrored>): String = json.encodeToString(portals).encodeUtf8().sha256().hex()

/** What the VPS's Cobalt answered. */
internal class Answer(val status: Int, val text: String) {
    /** The answer's word for why it refused; empty when it gave none. */
    val code: String get() = runCatching { json.decodeFromString<Refusal>(text).code }.getOrDefault("")
}

@Serializable
private data class Refusal(val code: String = "")

/** The VPS's own Cobalt, at [port] there and nowhere else, spoken to by [dialer] as a page speaks to it. */
internal open class FarCobalt(dialer: Dialer, private val port: Int, private val password: String) {

    // By a Router of its own, to 127.0.0.1 of the far end and not of this one.
    private val client = Router().let { router ->
        router.through { _, port -> dialer.dial("127.0.0.1", port) }
        router.route(OkHttpClient()).newBuilder().readTimeout(30, TimeUnit.SECONDS).cookieJar(Session()).build()
    }

    private class Session : CookieJar {
        private var kept = emptyList<Cookie>()
        override fun loadForRequest(url: HttpUrl) = kept
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            kept = cookies
        }
    }

    /** One request, answered whatever the status. [client] is who is asking, for what wants to know. */
    fun ask(method: String, path: String, body: String? = null, client: String? = null): Answer {
        val request = Request.Builder().url("http://$HOST:$port$path")
            .method(method, body?.toRequestBody("application/json".toMediaType()) ?: if (method == "POST" || method == "PUT") "".toRequestBody() else null)
        if (client != null) request.header("X-Cobalt-Client", client)
        return this.client.newCall(request.build()).execute().use { r -> Answer(r.code, r.body?.string().orEmpty()) }
    }

    protected fun call(method: String, path: String, body: String? = null): String {
        val answer = ask(method, path, body)
        if (answer.status !in 200..299) throw IOException("The VPS's Cobalt answered ${answer.status}: ${answer.text.take(200)}")
        return answer.text
    }

    fun signIn() {
        call("POST", "/api/login", """{"password":${json.encodeToString(password)}}""")
    }

    private companion object {
        /** Any name not at home does: it is never looked up. */
        const val HOST = "cobalt.vps"
    }
}

/** The copy of the portals that the VPS's Cobalt keeps. */
internal class Mirror(dialer: Dialer, port: Int, password: String) : FarCobalt(dialer, port, password) {

    /**
     * Makes the far Cobalt hold [portals], and gives [keep] what it then has
     * of ours: also when it throws part-way, so that the next copy carries on
     * and adds nothing twice. A portal that was there already, at the same
     * address with the same MAC, is taken for ours; one that never came from
     * here is left alone.
     */
    fun copy(portals: List<Mirrored>, was: Copied, keep: (Copied) -> Unit) {
        val ids = LinkedHashMap(was.ids)
        try {
            signIn()
            val there = json.decodeFromString(ListSerializer(Mirrored.serializer()), call("GET", "/api/profiles")).associateBy { it.id }
            ids.values.retainAll(there.keys)
            val taken = HashSet(ids.values)
            for (p in portals) {
                val id = ids[p.id] ?: there.values.firstOrNull { it.id !in taken && it.portalUrl == p.portalUrl && it.mac == p.mac }?.id
                val draft = json.encodeToString(p.copy(id = ""))
                val now = when {
                    id == null -> json.decodeFromString<Mirrored>(call("POST", "/api/profiles", draft)).id
                    there.getValue(id).copy(id = "") != p.copy(id = "") -> id.also { call("PUT", "/api/profiles/$id", draft) }
                    else -> id
                }
                taken += now
                ids[p.id] = now
            }
            val here = portals.mapTo(HashSet()) { it.id }
            for ((mine, theirs) in ids.toMap()) if (mine !in here) {
                call("DELETE", "/api/profiles/$theirs")
                ids -= mine
            }
        } catch (e: Exception) {
            keep(was.copy(ids = ids, hash = ""))
            throw e as? IOException ?: IOException(e.message, e)
        }
        keep(Copied(ids, hashOf(portals), System.currentTimeMillis()))
    }
}
