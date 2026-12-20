package io.cobalt.tv.browse

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The channels watched last on each portal, newest first, and the list of
 * channels each portal was left on. Kept on the device: the portal knows
 * neither.
 *
 * - A channel appears once; watching it again moves it to the front.
 * - At most [max] are kept; the oldest falls off.
 * - Safe to call from any thread.
 */
class RecentChannels(private val store: KeyValue, private val max: Int = 20) {
    private val flows = HashMap<String, MutableStateFlow<List<String>>>()

    private fun flow(profileId: String): MutableStateFlow<List<String>> = synchronized(flows) {
        flows.getOrPut(profileId) {
            MutableStateFlow(store.get(recentKey(profileId)).orEmpty().lines().filter { it.isNotEmpty() }.take(max))
        }
    }

    /** Channel ids, the one watched last first. */
    fun ids(profileId: String): StateFlow<List<String>> = flow(profileId).asStateFlow()

    /** [channelId] was tuned to: it goes to the front. */
    fun watched(profileId: String, channelId: String) {
        if (channelId.isEmpty() || '\n' in channelId) return
        synchronized(flows) {
            val flow = flow(profileId)
            val next = push(flow.value, channelId, max)
            flow.value = next
            store.put(recentKey(profileId), next.joinToString("\n"))
        }
    }

    /** The list of channels (a genre's id) [profileId] was left on; null if none was kept. */
    fun lastList(profileId: String): String? = store.get(listKey(profileId))

    fun setLastList(profileId: String, genreId: String) = store.put(listKey(profileId), genreId)

    /** Forgets what was kept for [profileId]: the portal has been removed. */
    fun forget(profileId: String) {
        synchronized(flows) {
            store.put(recentKey(profileId), null)
            store.put(listKey(profileId), null)
            flows[profileId]?.value = emptyList()
        }
    }

    companion object {
        /** The made-up genre whose channels are the ones watched last. */
        const val GENRE_ID = "cobalt:recent"

        private fun recentKey(profileId: String) = "recent/$profileId"
        private fun listKey(profileId: String) = "list/$profileId"

        /** [list] with [id] at the front, once, and no longer than [max]. */
        fun push(list: List<String>, id: String, max: Int): List<String> =
            (listOf(id) + list.filter { it != id }).take(max.coerceAtLeast(1))
    }
}
