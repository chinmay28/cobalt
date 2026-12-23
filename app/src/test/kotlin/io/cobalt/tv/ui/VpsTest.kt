package io.cobalt.tv.ui

import androidx.compose.ui.input.key.Key
import io.cobalt.profiles.ProfileDraft
import io.cobalt.tv.Screen
import io.cobalt.vps.Problem
import io.cobalt.vps.Setup
import io.cobalt.vps.Target
import io.cobalt.vps.fake.FakeVps
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Going by a VPS, set up from a Fire TV with its remote, against a pretend
 * one that is a real SSH server: from the settings to the diagnostics that
 * say nothing went straight out.
 */
class VpsTest : AppScenario() {
    private val vps = FakeVps()

    @After
    fun stopVps() = vps.close()

    @Test
    fun `set up a VPS, and see that everything goes by it`() {
        portal.serveStreams = true
        waitForText("Set up your first portal")
        rule.runOnUiThread { vm.saveProfile(null, ProfileDraft(name = "Living room", portalUrl = portal.url, mac = "00:1A:79:00:00:01")) }
        waitForText("Harbour News 24")
        rule.runOnUiThread { vm.openSettings() }
        waitForText("Save to SAND")
        press("Set up VPS proxy")
        waitForText("VPS address")
        press("Next")
        waitForText("Required")
        shot("30-vps-address")

        // The address, as the TV's keyboard would leave it; then the key, on the screen and as a picture.
        rule.runOnUiThread { vm.onVps { aim(Target("127.0.0.1", vps.port)) } }
        rule.waitUntil(10_000) { vm.vps.value.publicKey.isNotEmpty() }
        waitForText("Scan it with a phone")
        waitForText("ecdsa-sha2-nistp256 ")
        shot("31-vps-key")

        // Not added yet: it says so, once the machine has been agreed to.
        press("I've added it")
        waitForText("Is this your VPS?")
        key(Key.DirectionCenter)
        waitForText("The VPS doesn't know the key")
        assertEquals(Problem.KEY_REFUSED, vm.vps.value.setup?.problem)

        vps.pauseMillis = 400
        vps.authorize("root", vm.vps.value.publicKey)
        press("Try again")
        waitForText("The source, and a build of it")
        shot("32-vps-setting-up")
        waitForText("Everything goes by the VPS")
        assertEquals(Setup.Phase.DONE, vm.vps.value.setup?.phase)
        assertEquals("Living room", vps.cobalt.names())
        assertFalse(vps.authorized("root"))

        press("See where things go")
        waitForText("Straight from here: 0.")
        assertTrue(vm.ways().viaVps)
        shot("33-vps-diagnostics")
        back()
        assertTrue(vm.screen is Screen.Vps)

        // Asked twice before it goes straight again.
        press("Switch it off")
        assertTrue(vm.vps.value.on)
        press("Yes, go straight from here")
        waitForText("Switched off")
        assertFalse(vm.ways().viaVps)
    }
}
