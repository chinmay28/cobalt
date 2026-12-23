package io.cobalt.tv

import io.cobalt.vps.Problem
import io.cobalt.vps.Setup
import io.cobalt.vps.Target
import io.cobalt.vps.TunnelState
import io.cobalt.vps.VpsStatus
import io.cobalt.vps.Ways
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VpsTextTest {
    private val aimed = VpsStatus(target = Target("203.0.113.7"), publicKey = "k")
    private val on = aimed.copy(ready = true, on = true, tunnel = TunnelState(true, 0))
    private fun VpsStatus.at(phase: Setup.Phase) = copy(setup = Setup(phase, percent = 42))

    @Test
    fun `the screen follows how the VPS stands`() {
        assertEquals(VpsStage.AIM, VpsStage.of(VpsStatus()))
        assertEquals(VpsStage.KEY, VpsStage.of(aimed))
        assertEquals(VpsStage.RUNNING, VpsStage.of(aimed.at(Setup.Phase.RUNNING)))
        assertEquals(VpsStage.ASKING, VpsStage.of(aimed.at(Setup.Phase.ASKING)))
        assertEquals(VpsStage.FAILED, VpsStage.of(aimed.at(Setup.Phase.FAILED)))
        assertEquals(VpsStage.ON, VpsStage.of(on.at(Setup.Phase.DONE)))
        assertEquals(VpsStage.ON, VpsStage.of(VpsStatus(on = true, lost = true)))
        assertEquals(VpsStage.OFF, VpsStage.of(on.copy(on = false)))
    }

    @Test
    fun `what was asked for shows, but not over a setup under way`() {
        assertEquals(VpsStage.KEY, VpsStage.of(on, VpsStage.KEY))
        assertEquals(VpsStage.AIM, VpsStage.of(aimed.at(Setup.Phase.FAILED), VpsStage.AIM))
        assertEquals(VpsStage.RUNNING, VpsStage.of(aimed.at(Setup.Phase.RUNNING), VpsStage.KEY))
    }

    @Test
    fun `a line for the settings`() {
        assertEquals("", VpsText.summary(VpsStatus()))
        assertTrue("42%" in VpsText.summary(aimed.at(Setup.Phase.RUNNING)))
        assertTrue("goes by 203.0.113.7" in VpsText.summary(on))
        assertTrue("tunnel is down" in VpsText.summary(on.copy(tunnel = TunnelState(false, 0))))
        assertTrue(VpsText.summary(on.at(Setup.Phase.FAILED)).startsWith("On."))
    }

    @Test
    fun `it is said to be all right only when nothing went straight out`() {
        val up = TunnelState(true, 0)
        val good = VpsText.verdict(Ways(0, viaVps = true, vps = 9), up)
        assertTrue(good.good && "By the VPS: 9. Straight from here: 0." in good.body)
        assertTrue("On your own network: 2." in VpsText.verdict(Ways(0, viaVps = true, home = 2), up).body)
        for (not in listOf(VpsText.verdict(Ways(0, viaVps = true, vps = 9, direct = 1), up), VpsText.verdict(Ways(0, viaVps = true), up.copy(up = false)))) {
            assertTrue(not.bad && !not.good)
        }
        assertFalse(VpsText.verdict(Ways(0, viaVps = false, direct = 3), null).good)
    }

    @Test
    fun `every problem has its words`() {
        val titles = Problem.entries.map { VpsText.problem(it).title }
        assertEquals(titles.size, titles.toSet().size)
        assertTrue("no route" in VpsText.problem(Problem.PROVIDER_BLOCKED, "no route").body)
    }
}
