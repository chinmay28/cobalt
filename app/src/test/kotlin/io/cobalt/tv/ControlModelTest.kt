package io.cobalt.tv

import io.cobalt.vps.ClientView
import io.cobalt.vps.ControlException
import io.cobalt.vps.ControlLink
import io.cobalt.vps.Played
import io.cobalt.vps.Policy
import io.cobalt.vps.PrimaryView
import io.cobalt.vps.Standing
import io.cobalt.vps.WatchedPage
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ControlModelTest {

    /** A VPS with two clients, "me" and "kid"; [primary] is whoever holds the part, [held] whether it can be taken. */
    private class Vps : ControlLink {
        var primary: String? = "other"
        var held = true
        val clients = mutableListOf(ClientView("me", "Here"), ClientView("kid", "Kid's TV"))
        val policies = mutableListOf<Policy>()
        val played = (1..5).map { Played("film", "Film $it", seq = it.toLong(), client = if (it % 2 == 0) "kid" else "me") }
        var down = false

        private fun here(): Standing {
            if (down) throw ControlException("UNREACHABLE")
            val me = clients.first { it.id == "me" }
            return Standing(me, primary?.let { PrimaryView(it) }, primary == "me", primary == null || primary == "me", primary == null || !held, primary == null || primary == "me" || me.direct, policies.firstOrNull { it.id == me.policy })
        }

        private fun first() {
            here()
            if (primary != null && primary != "me") throw ControlException("NOT_PRIMARY")
        }

        override suspend fun standing() = here()
        override suspend fun claim(): Standing {
            if (primary != null && primary != "me" && held) throw ControlException("PRIMARY_HELD")
            primary = "me"
            return here()
        }
        override suspend fun resign(): Standing {
            primary = null
            return here()
        }
        override suspend fun clients(): List<ClientView> { first(); return clients.map { it.copy(primary = it.id == primary) } }
        override suspend fun setClient(id: String, policy: String?, direct: Boolean?) {
            first()
            clients.replaceAll { if (it.id == id) it.copy(policy = policy ?: it.policy, direct = direct ?: it.direct) else it }
        }
        override suspend fun removeClient(id: String) { first(); clients.removeAll { it.id == id } }
        override suspend fun policies(): List<Policy> { first(); return policies.toList() }
        override suspend fun savePolicy(policy: Policy): Policy {
            first()
            if (policy.name.isBlank()) throw ControlException("INVALID_POLICY")
            val kept = if (policy.id.isEmpty()) policy.copy(id = "p${policies.size + 1}") else policy
            policies.removeAll { it.id == kept.id }
            policies += kept
            return kept
        }
        override suspend fun deletePolicy(id: String) { first(); policies.removeAll { it.id == id } }
        override suspend fun watched(client: String, before: Long, limit: Int): WatchedPage {
            first()
            val all = played.filter { (client.isEmpty() || it.client == client) && (before == 0L || it.seq < before) }.reversed()
            return WatchedPage(all.take(limit), if (all.size > limit) all[limit - 1].seq else 0)
        }
    }

    private fun TestScope.model(vps: Vps = Vps()) = ControlModel(vps, this, pageSize = 2) to vps

    @Test
    fun `one that is not the primary sees how it stands and no more`() = runTest {
        val (model, _) = model()
        model.refresh()
        assertTrue(model.ui.value.loading)
        runCurrent()
        val ui = model.ui.value
        assertFalse(ui.loading)
        assertEquals("other", ui.standing?.primary?.id)
        assertTrue(ui.clients.isEmpty())
        model.claim()
        runCurrent()
        assertEquals("PRIMARY_HELD", model.ui.value.failure)
        assertFalse(model.ui.value.standing!!.isPrimary)
    }

    @Test
    fun `the primary writes a policy, gives it out, and lets a client go straight`() = runTest {
        val (model, vps) = model()
        vps.held = false
        model.claim()
        runCurrent()
        assertTrue(model.ui.value.standing!!.isPrimary)
        assertEquals(listOf("Here", "Kid's TV"), model.ui.value.clients.map { it.name })
        model.save(Policy(name = "Kids"))
        runCurrent()
        val policy = model.ui.value.policies.single()
        model.assign("kid", policy.id)
        model.assign("me", policy.id)
        model.allowDirect("kid", true)
        runCurrent()
        val kid = model.ui.value.clients.first { it.id == "kid" }
        assertEquals(policy.id, kid.policy)
        assertTrue(kid.direct)
        assertEquals(policy, model.ui.value.standing?.policy)
        model.save(Policy(name = " "))
        runCurrent()
        assertEquals("INVALID_POLICY", model.ui.value.failure)
        model.delete(policy.id)
        model.remove("kid")
        runCurrent()
        assertNull(model.ui.value.failure)
        assertTrue(model.ui.value.policies.isEmpty())
        assertEquals(listOf("me"), model.ui.value.clients.map { it.id })
        // Giving the part up leaves nobody the primary, and so everyone in charge.
        model.resign()
        runCurrent()
        assertFalse(model.ui.value.standing!!.isPrimary)
        assertTrue(model.ui.value.standing!!.inCharge)
        assertEquals(listOf("me"), model.ui.value.clients.map { it.id })
    }

    @Test
    fun `while nobody is the primary, this client has its rights without taking the part`() = runTest {
        val (model, vps) = model()
        vps.primary = null
        model.refresh()
        runCurrent()
        val ui = model.ui.value
        assertTrue(ui.standing!!.inCharge && !ui.standing!!.isPrimary && ui.standing!!.direct)
        assertEquals(listOf("Here", "Kid's TV"), ui.clients.map { it.name })
        model.save(Policy(name = "Kids"))
        runCurrent()
        assertNull(model.ui.value.failure)
        assertEquals(listOf("Kids"), model.ui.value.policies.map { it.name })
        // Once another is, it has them no more.
        vps.primary = "other"
        model.refresh()
        runCurrent()
        assertFalse(model.ui.value.standing!!.inCharge)
        assertTrue(model.ui.value.clients.isEmpty() && model.ui.value.policies.isEmpty())
    }

    @Test
    fun `what was watched comes a page at a time, newest first`() = runTest {
        val (model, vps) = model()
        vps.primary = "me"
        model.refresh()
        model.watched()
        runCurrent()
        assertEquals(listOf("Film 5", "Film 4"), model.ui.value.watched!!.entries.map { it.title })
        model.more()
        model.more()
        runCurrent()
        assertEquals(listOf(5L, 4L, 3L, 2L), model.ui.value.watched!!.entries.map { it.seq })
        model.more()
        runCurrent()
        assertEquals(5, model.ui.value.watched!!.entries.size)
        assertEquals(0, model.ui.value.watched!!.next)
        model.more()
        runCurrent()
        assertEquals(5, model.ui.value.watched!!.entries.size)
        // One client's.
        model.watched("kid")
        runCurrent()
        assertEquals(listOf("Film 4", "Film 2"), model.ui.value.watched!!.entries.map { it.title })
        model.closeWatched()
        assertNull(model.ui.value.watched)
    }

    @Test
    fun `a VPS that cannot be asked is said, and what was known stays`() = runTest {
        val (model, vps) = model()
        model.refresh()
        runCurrent()
        vps.down = true
        model.refresh()
        runCurrent()
        assertEquals("UNREACHABLE", model.ui.value.failure)
        assertEquals("other", model.ui.value.standing?.primary?.id)
    }
}
