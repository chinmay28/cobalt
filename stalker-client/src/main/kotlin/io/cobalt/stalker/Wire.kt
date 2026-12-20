package io.cobalt.stalker

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/*
 * Reading what portals send. Portals disagree about types — an id is a number
 * on one and a string on the next, a timestamp likewise — so nothing here is
 * bound to a schema: each field is read for what it means, whatever its type.
 */

private val json = Json { isLenient = true; ignoreUnknownKeys = true }

/** One answer from the API, read as far as the envelope. */
internal sealed interface Reply {
    /** `{"js": …}`. [js] may be JsonNull. */
    data class Payload(val js: JsonElement) : Reply

    /** The portal said, one way or another, that the token is no good. */
    data object Unauthorized : Reply
}

internal fun readReply(code: Int, body: String): Reply {
    if (code == 401 || code == 403) return Reply.Unauthorized
    if (code !in 200..299) fail(PortalError.Http(code))
    val text = body.trim().removePrefix("\uFEFF")
    // Some portals answer an expired token in plain text with a 200.
    if (text.startsWith("Authorization failed", ignoreCase = true)) return Reply.Unauthorized
    val root = try {
        json.parseToJsonElement(text)
    } catch (e: SerializationException) {
        fail(PortalError.Malformed("not JSON: ${text.take(60)}"))
    } catch (e: IllegalArgumentException) {
        fail(PortalError.Malformed("not JSON: ${text.take(60)}"))
    }
    val obj = root as? JsonObject ?: fail(PortalError.Malformed("no envelope"))
    return Reply.Payload(obj["js"] ?: JsonNull)
}

/**
 * An answer to an authenticated call that means "who are you?": no payload,
 * or a bare empty string or false. An empty array is a real answer (a channel
 * with no guide, say).
 */
internal fun JsonElement.isEmptyPayload(): Boolean = when (this) {
    is JsonNull -> true
    is JsonPrimitive -> contentOrNull.let { it == null || it.isEmpty() || it == "false" }
    else -> false
}

internal fun JsonElement?.obj(): JsonObject? = this as? JsonObject
internal fun JsonElement?.arr(): JsonArray? = this as? JsonArray

/** A field as text, whatever its JSON type; null if absent, null or blank. */
internal fun JsonObject.text(key: String): String? {
    val v = this[key] as? JsonPrimitive ?: return null
    return v.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
}

internal fun JsonObject.long(key: String): Long? = text(key)?.let { it.toLongOrNull() ?: it.toDoubleOrNull()?.toLong() }

internal fun JsonObject.int(key: String): Int? = long(key)?.let { if (it in Int.MIN_VALUE..Int.MAX_VALUE) it.toInt() else null }

/** A field that portals send as 1, "1" or true. */
internal fun JsonObject.flag(key: String): Boolean = text(key)?.lowercase().let { it == "1" || it == "true" }
