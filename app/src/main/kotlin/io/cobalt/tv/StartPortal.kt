package io.cobalt.tv

/**
 * Which portal is opened without being asked for, as the app starts; null to
 * show the list of them. The one that was open last ([lastId]) if it is
 * still among [ids]; failing that, the only one there is. With several and
 * none of them the last, the choice is the person's. The rule is the web
 * app's too (js/opening.js).
 */
fun opensAtStart(ids: List<String>, lastId: String?): String? =
    lastId?.takeIf { it in ids } ?: ids.singleOrNull()
