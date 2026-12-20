package io.cobalt.stalker

import java.io.IOException

/**
 * What happened between the app and a portal, kept so it can be shown on the
 * TV itself: every request and its answer ([Exchange]) and the app's own
 * notes ([Note]), newest last. Holds at most [capacity] entries, dropping the
 * oldest. Safe to use from any thread.
 *
 * Nothing is redacted: this is for the person at the TV, about their own
 * account. Only the bearer token is shortened, since nobody needs to read it.
 */
public class DiagnosticsLog(
    private val capacity: Int = DEFAULT_CAPACITY,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    init {
        require(capacity > 0) { "capacity must be positive" }
    }

    public sealed interface Entry {
        public val atMillis: Long
    }

    /** A line the app wrote about what it was doing. */
    public data class Note(override val atMillis: Long, val text: String) : Entry

    /**
     * One GET. [code] and [body] are null when no answer came, and [failure]
     * says why. [body] is cut to [MAX_BODY] characters; [bodyLength] is the whole.
     */
    public data class Exchange(
        override val atMillis: Long,
        val url: String,
        val headers: Map<String, String>,
        val durationMillis: Long,
        val code: Int?,
        val body: String?,
        val bodyLength: Int,
        val failure: String?,
    ) : Entry {
        /** The API call this was, e.g. "handshake", read from the query. */
        val action: String? get() = query["action"]

        /** The query's parameters, decoded, in order. */
        val query: Map<String, String> get() = queryOf(url)

        /** The URL without its query. */
        val path: String get() = url.substringBefore('?')
    }

    private val entries = ArrayDeque<Entry>()
    private val listeners = mutableListOf<() -> Unit>()

    public fun note(text: String) {
        add(Note(clock(), text))
    }

    public fun exchange(
        url: String,
        headers: Map<String, String>,
        startedAtMillis: Long,
        response: HttpResponse?,
        failure: Throwable?,
    ) {
        val body = response?.body
        add(
            Exchange(
                atMillis = startedAtMillis,
                url = url,
                headers = headers.mapValues { (name, value) -> if (name.equals("Authorization", true)) shortenToken(value) else value },
                durationMillis = (clock() - startedAtMillis).coerceAtLeast(0),
                code = response?.code,
                body = body?.let { if (it.length > MAX_BODY) it.take(MAX_BODY) + "…" else it },
                bodyLength = body?.length ?: 0,
                failure = failure?.let { "${it.javaClass.simpleName}: ${it.message.orEmpty()}".trimEnd(' ', ':') },
            ),
        )
    }

    /** Everything kept, oldest first. */
    public fun entries(): List<Entry> = synchronized(this) { entries.toList() }

    public fun clear() {
        synchronized(this) { entries.clear() }
        notifyListeners()
    }

    /** Called after every change, on the thread that made it. */
    public fun addListener(listener: () -> Unit) {
        synchronized(this) { listeners += listener }
    }

    public fun removeListener(listener: () -> Unit) {
        synchronized(this) { listeners -= listener }
    }

    private fun add(entry: Entry) {
        synchronized(this) {
            entries.addLast(entry)
            while (entries.size > capacity) entries.removeFirst()
        }
        notifyListeners()
    }

    private fun notifyListeners() {
        synchronized(this) { listeners.toList() }.forEach { it() }
    }

    public companion object {
        public const val DEFAULT_CAPACITY: Int = 200
        public const val MAX_BODY: Int = 1_500

        internal fun shortenToken(value: String): String {
            val token = value.substringAfter(' ', "")
            if (token.length <= 8) return value
            return value.substringBefore(' ') + " " + token.take(6) + "…(${token.length} chars)"
        }

        internal fun queryOf(url: String): Map<String, String> {
            val query = url.substringAfter('?', "")
            if (query.isEmpty()) return emptyMap()
            return query.split('&').filter { it.isNotEmpty() }.associate { part ->
                val name = part.substringBefore('=')
                val value = part.substringAfter('=', "")
                decode(name) to decode(value)
            }
        }

        private fun decode(s: String): String =
            runCatching { java.net.URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)
    }
}

/**
 * An [HttpClient] that records each request and its answer, or the failure,
 * in [log], then hands the result on unchanged.
 */
public class RecordingHttpClient(
    private val delegate: HttpClient,
    private val log: DiagnosticsLog,
    private val clock: () -> Long = System::currentTimeMillis,
) : HttpClient {
    override suspend fun get(url: String, headers: Map<String, String>): HttpResponse {
        val started = clock()
        val response = try {
            delegate.get(url, headers)
        } catch (e: IOException) {
            log.exchange(url, headers, started, response = null, failure = e)
            throw e
        }
        log.exchange(url, headers, started, response, failure = null)
        return response
    }
}
