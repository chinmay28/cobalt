package io.cobalt.tv

import io.cobalt.vps.ClientView
import io.cobalt.vps.ControlException
import io.cobalt.vps.ControlLink
import io.cobalt.vps.Played
import io.cobalt.vps.Policy
import io.cobalt.vps.PolicyCategory
import io.cobalt.vps.Standing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** A section of the open portal that a policy can narrow, with every category it has. */
data class RuledSection(val section: String, val title: String, val categories: List<PolicyCategory>)

/** The open portal as a policy knows it, and what of it can be narrowed. */
data class RuledPortal(val key: String, val name: String, val sections: List<RuledSection>)

/** What was watched, as far as it has been fetched, newest first. */
data class WatchedUi(
    /** Whose; empty for everyone's. */
    val client: String = "",
    val entries: List<Played> = emptyList(),
    /** What the page after is asked by; 0 when there is none. */
    val next: Long = 0,
    val loading: Boolean = false,
)

data class ControlUi(
    /** Null until the VPS has answered. */
    val standing: Standing? = null,
    /** Every client, and every policy: the primary's to see, empty for anyone else. */
    val clients: List<ClientView> = emptyList(),
    val policies: List<Policy> = emptyList(),
    val loading: Boolean = false,
    /** Why the last thing asked was not done, as a [ControlException.code]; null when it was. */
    val failure: String? = null,
    val watched: WatchedUi? = null,
)

/**
 * The clients of the VPS as the screen for them shows them: how this one
 * stands and, for the primary, the clients, the policies and what was
 * watched.
 *
 * Every method returns at once and [ui] says what came of it. After a
 * change everything is asked for again, so what shows is what the VPS has.
 * What was watched comes a page at a time: [watched] starts it, [more] adds
 * the page after.
 */
class ControlModel(private val link: ControlLink, private val scope: CoroutineScope, private val pageSize: Int = 50) {
    private val _ui = MutableStateFlow(ControlUi())
    val ui: StateFlow<ControlUi> = _ui.asStateFlow()
    private var watching: Job? = null

    private fun run(act: suspend () -> Unit) {
        _ui.update { it.copy(loading = true, failure = null) }
        scope.launch {
            val failure = try {
                act()
                load()
                null
            } catch (e: ControlException) {
                // What is known may no longer hold; what can still be had is shown.
                runCatching { load() }
                e.code
            }
            _ui.update { it.copy(loading = false, failure = failure) }
        }
    }

    private suspend fun load() {
        val standing = link.standing()
        val clients = if (standing.isPrimary) link.clients() else emptyList()
        val policies = if (standing.isPrimary) link.policies() else emptyList()
        _ui.update { it.copy(standing = standing, clients = clients, policies = policies, watched = it.watched.takeIf { standing.isPrimary }) }
    }

    fun refresh() = run { }
    fun claim() = run { link.claim() }
    fun resign() = run { link.resign() }

    /** Puts [client] under the policy with the id [policy]; under none for "". */
    fun assign(client: String, policy: String) = run { link.setClient(client, policy = policy) }

    /** Says whether [client] may switch the proxy off and reach the portals straight. */
    fun allowDirect(client: String, allowed: Boolean) = run { link.setClient(client, direct = allowed) }
    fun remove(client: String) = run { link.removeClient(client) }
    fun save(policy: Policy) = run { link.savePolicy(policy) }
    fun delete(policy: String) = run { link.deletePolicy(policy) }

    /** Shows what [client] watched, or what everyone did for "", from the newest. */
    fun watched(client: String = "") {
        watching?.cancel()
        _ui.update { it.copy(watched = WatchedUi(client, loading = true), failure = null) }
        page(client, 0)
    }

    /** The page after what is showing, unless one is on its way or there is none. */
    fun more() {
        val now = _ui.value.watched ?: return
        if (now.loading || now.next == 0L) return
        _ui.update { it.copy(watched = now.copy(loading = true)) }
        page(now.client, now.next)
    }

    fun closeWatched() {
        watching?.cancel()
        _ui.update { it.copy(watched = null) }
    }

    private fun page(client: String, before: Long) {
        watching = scope.launch {
            val got = try {
                link.watched(client, before, pageSize)
            } catch (e: ControlException) {
                _ui.update { it.copy(failure = e.code, watched = it.watched?.copy(loading = false)) }
                return@launch
            }
            _ui.update { ui ->
                val was = ui.watched?.takeIf { it.client == client } ?: return@update ui
                ui.copy(watched = was.copy(entries = was.entries + got.entries, next = got.next, loading = false))
            }
        }
    }
}
