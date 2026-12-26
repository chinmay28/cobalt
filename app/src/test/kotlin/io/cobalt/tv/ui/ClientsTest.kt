package io.cobalt.tv.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import io.cobalt.profiles.ProfileDraft
import io.cobalt.stalker.MediaSection
import io.cobalt.tv.Screen
import io.cobalt.vps.Target
import io.cobalt.vps.fake.FakeVps
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * One of the clients of a VPS, from a Fire TV with its remote: it cannot
 * leave the proxy until it is the primary; then it writes a policy, puts
 * itself under it, sees its lists narrowed, and reads what was watched.
 */
class ClientsTest : AppScenario() {
    private val vps = FakeVps()

    @After
    fun stopVps() = vps.close()

    /** OK on the [n]th control showing [text], where several do. */
    private fun pressNth(text: String, n: Int) {
        rule.onAllNodes(hasText(text) and hasClickAction())[n].performSemanticsAction(SemanticsActions.RequestFocus)
        rule.waitForIdle()
        key(Key.DirectionCenter)
    }

    @Test
    fun `become the primary, narrow the lists, and read what was watched`() {
        portal.serveStreams = true
        waitForText("Set up your first portal")
        rule.runOnUiThread { vm.saveProfile(null, ProfileDraft(name = "Living room", portalUrl = portal.url, mac = "00:1A:79:00:00:01")) }
        waitForText("Harbour News 24")
        rule.runOnUiThread { vm.openVps() }
        rule.runOnUiThread { vm.onVps { aim(Target("127.0.0.1", vps.port)) } }
        rule.waitUntil(10_000) { vm.vps.value.publicKey.isNotEmpty() }
        vps.authorize("root", vm.vps.value.publicKey)
        press("I've added it")
        waitForText("Is this your VPS?")
        key(Key.DirectionCenter)
        waitForText("Everything goes by the VPS", 60_000)

        // Not the primary, and nobody is: the proxy is not this client's to switch off.
        rule.waitUntil(15_000) { vm.vps.value.control.standing != null }
        waitForText("Only the primary client, or one it allows")
        assertFalse(vm.vps.value.control.mayLeave)
        rule.runOnUiThread { vm.onVps { switch(false) } }
        settle(500)
        assertTrue(vm.vps.value.on)

        press("Clients and restrictions")
        waitForText("Nobody is the primary client yet")
        shot("34-clients-nobody")
        press("Become the primary")
        waitForText("This is the primary client")
        waitForText("(this one, the primary)")
        rule.waitUntil(10_000) { vm.vps.value.control.mayLeave }

        // A policy: live TV to Kids, the video club to Comedy.
        press("New policy")
        waitForText("Live TV")
        key(Key.DirectionCenter)
        rule.onNode(hasSetTextAction()).performTextInput("Kids only")
        rule.onNode(hasSetTextAction()).performImeAction()
        rule.waitForIdle()
        pressNth("Only these", 0)
        waitForText("None chosen")
        press("Kids")
        waitForText("✓ Kids")
        pressNth("Only these", 1)
        press("Comedy")
        waitForText("✓ Comedy")
        shot("35-clients-policy")
        press("Save")
        waitForText("Live TV to 1 category · Video club to 1 category")

        // Given to this client itself.
        press(vm.control!!.ui.value.clients.single().name + " (this one, the primary)")
        waitForText("Without the proxy")
        press("Kids only")
        rule.waitUntil(10_000) { vm.vps.value.control.standing?.policy?.name == "Kids only" }
        shot("36-clients-client")
        back()
        waitForText("lists and searches are narrowed by “Kids only”")
        shot("37-clients-primary")
        back()
        back()

        // The channels are the Kids' alone, and the video club's categories Comedy and All.
        assertEquals(Screen.Browse, vm.screen)
        rule.waitUntil(10_000) { vm.channelsInGenre.value.map { it.name } == listOf("Cartoon Coast") }
        assertEquals(listOf("All", "Kids"), vm.liveShelf.value.shown.map { it.title }.filter { it == "All" || it == "Kids" || it == "News" })
        rule.runOnUiThread { vm.openLibrary(MediaSection.VOD) }
        rule.waitUntil(10_000) { vm.library?.ui?.value?.categories?.isNotEmpty() == true }
        assertEquals(listOf("All", "Comedy"), vm.library!!.ui.value!!.categories.map { it.title })
        back()

        // What is played is told to the VPS, and the primary reads it.
        rule.runOnUiThread { vm.tune(vm.channelsInGenre.value.first()) }
        // The link comes back off the main thread, whose clock here moves only when it is told to.
        val told = { vps.cobalt.played().any { it.endsWith("channel Cartoon Coast") } }
        repeat(40) {
            if (!told()) {
                rule.runOnUiThread { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500)) }
                settle(300)
            }
        }
        assertTrue("the VPS was told: ${vps.cobalt.played()}", told())
        rule.runOnUiThread { vm.openControl() }
        press("What was watched")
        waitForText("Cartoon Coast")
        waitForText("Channel · Kids · Living room")
        shot("38-clients-watched")
    }
}
