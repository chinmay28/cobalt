package io.cobalt.stalker

/** Takes what identifies the user out of text bound for a log. */
public object Redact {
    private val MAC = Regex("(?i)\\b([0-9a-f]{2})((?:[:-]|%3A)[0-9a-f]{2}){5}\\b")
    private val BEARER = Regex("(?i)(Bearer\\s+)\\S+")

    /** A URL without its query, where stream servers put tokens. */
    public fun url(url: String): String = url.substringBefore('?').let { if (it != url) "$it?…" else it }

    /** MACs, bearer tokens and queries masked. */
    public fun text(text: String): String = text
        .replace(MAC) { "${it.groupValues[1]}:…" }
        .replace(BEARER) { "${it.groupValues[1]}…" }
        .replace(Regex("\\?\\S*")) { "?…" }
}
