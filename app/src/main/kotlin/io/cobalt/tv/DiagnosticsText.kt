package io.cobalt.tv

import io.cobalt.stalker.DiagnosticsLog
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** A [DiagnosticsLog] entry as the Diagnostics screen shows it: a title, then sections of lines. */
data class DiagnosticsCard(
    val time: String,
    val title: String,
    /** Short, coloured as good news or bad; null for a note. */
    val status: String?,
    val failed: Boolean,
    val sections: List<Pair<String, List<String>>>,
)

class DiagnosticsText(private val zone: ZoneId = ZoneId.systemDefault()) {
    private val hms = DateTimeFormatter.ofPattern("HH:mm:ss")

    fun card(entry: DiagnosticsLog.Entry): DiagnosticsCard {
        val time = hms.format(Instant.ofEpochMilli(entry.atMillis).atZone(zone))
        return when (entry) {
            is DiagnosticsLog.Note -> DiagnosticsCard(time, entry.text, status = null, failed = false, sections = emptyList())
            is DiagnosticsLog.Exchange -> exchange(time, entry)
        }
    }

    private fun exchange(time: String, e: DiagnosticsLog.Exchange): DiagnosticsCard {
        val status = when {
            e.code != null -> "HTTP ${e.code} · ${e.durationMillis} ms"
            else -> "no answer · ${e.durationMillis} ms"
        }
        val failed = e.code == null || e.code !in 200..299
        val title = listOfNotNull(e.query["type"], e.action).joinToString(" · ").ifEmpty { "GET" }
        // What came back first: it is what explains a failure. The query is
        // one wrapped paragraph, so a whole call fits on the screen.
        val sections = buildList {
            e.failure?.let { add("Failure" to listOf(it)) }
            e.body?.let { body ->
                val shown = if (body.length < e.bodyLength) " (first ${body.length - 1} of ${e.bodyLength} characters)" else ""
                add("Answer$shown" to listOf(body.ifEmpty { "(empty)" }))
            }
            add("Request" to listOf("GET ${e.path}"))
            if (e.query.isNotEmpty()) add("Query" to listOf(e.query.entries.joinToString("   ") { (k, v) -> "$k=$v" }))
            if (e.headers.isNotEmpty()) add("Headers sent" to e.headers.map { (k, v) -> "$k: $v" })
        }
        return DiagnosticsCard(time, title, status, failed, sections)
    }
}
