package io.cobalt.tv.browse

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The pinned and hidden categories of every list of them, kept on the device.
 * A list of categories is named by a scope: a portal's live genres, or one of
 * its media sections ([liveScope], [mediaScope]), so each portal and each
 * section has its own.
 *
 * - [prefs] changes the moment something is pinned or hidden, and is what the
 *   store holds: a new process reads the same.
 * - Safe to call from any thread.
 */
class CategoryBook(private val store: KeyValue) {
    private val flows = HashMap<String, MutableStateFlow<CategoryPrefs>>()

    private fun flow(scope: String): MutableStateFlow<CategoryPrefs> = synchronized(flows) {
        flows.getOrPut(scope) { MutableStateFlow(CategoryPrefs.decode(store.get(scope))) }
    }

    fun prefs(scope: String): StateFlow<CategoryPrefs> = flow(scope).asStateFlow()

    /** Pins [id] if it is not pinned, unpins it if it is. @return whether it is now pinned. */
    fun togglePin(scope: String, id: String): Boolean = change(scope) { it.withPinned(id, !it.isPinned(id)) }.isPinned(id)

    /** Hides [id] if it is shown, shows it if it is hidden. @return whether it is now hidden. */
    fun toggleHidden(scope: String, id: String): Boolean = change(scope) { it.withHidden(id, !it.isHidden(id)) }.isHidden(id)

    /**
     * Moves the pinned [id] up ([by] below 0) or down among the pinned ones
     * that [present] says are on show. @return whether it moved.
     */
    fun move(scope: String, id: String, by: Int, present: (String) -> Boolean = { true }): Boolean {
        val before = prefs(scope).value
        return change(scope) { it.moved(id, by, present) } != before
    }

    /** Forgets what was kept for [profileId]: the portal has been removed. */
    fun forget(profileId: String) {
        val prefix = "$PREFIX$profileId/"
        store.forget(prefix)
        synchronized(flows) {
            flows.filterKeys { it.startsWith(prefix) }.values.forEach { it.value = CategoryPrefs() }
        }
    }

    private fun change(scope: String, by: (CategoryPrefs) -> CategoryPrefs): CategoryPrefs = synchronized(flows) {
        val flow = flow(scope)
        val next = by(flow.value)
        flow.value = next
        store.put(scope, next.encode().ifEmpty { null })
        next
    }

    companion object {
        private const val PREFIX = "categories/"

        /** The scope of a portal's live TV genres. */
        fun liveScope(profileId: String): String = "$PREFIX$profileId/itv"

        /** The scope of one media section's categories: [sectionType] is "vod", "series"… */
        fun mediaScope(profileId: String, sectionType: String): String = "$PREFIX$profileId/$sectionType"
    }
}
