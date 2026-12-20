package io.cobalt.tv.ui

import android.os.Looper
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import io.cobalt.profiles.ProfileDraft
import io.cobalt.stalker.MediaSection
import io.cobalt.tv.FormFactor
import io.cobalt.tv.Screen
import org.junit.Assert.assertEquals
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * The same app on a phone held upright: one column, chips to swipe, a
 * mini-player, and taps where the TV takes the remote.
 */
@OptIn(ExperimentalTestApi::class)
@Config(qualifiers = "w411dp-h891dp-port-xxhdpi")
class PhoneTest : AppScenario() {

    private fun tap(text: String) {
        rule.onNode(hasText(text) and hasClickAction()).performClick()
        rule.waitForIdle()
    }

    @Test
    fun `a phone gets the touch layout`() {
        assertEquals(FormFactor.TOUCH, rule.activity.formFactor)
        waitForText("Set up your first portal")
        shot("p1-welcome")

        // A tap on a text box puts the cursor in it, which brings up the keyboard.
        tap("Add a portal")
        rule.waitUntil(10_000) { vm.screen is Screen.Editor }
        val name = rule.onAllNodes(hasSetTextAction())[0]
        name.performClick()
        rule.waitForIdle()
        name.assertIsFocused()
        name.performTextInput("Phone")
        waitForText("Phone")
        shot("p0-editor")
        back()
        rule.waitUntil(10_000) { vm.screen !is Screen.Editor }
        rule.runOnUiThread {
            vm.saveProfile(null, ProfileDraft(name = "Living room", portalUrl = portal.url, mac = "00:1A:79:00:00:01"))
        }
        waitForText("Harbour News 24")
        // A tap watches full screen; Back leaves it playing, small, above the list.
        tap("Harbour News 24")
        rule.waitUntil(10_000) { vm.screen == Screen.Player }
        back()
        rule.waitUntil(10_000) { vm.screen == Screen.Browse }
        waitForText("Tap for full screen")
        shot("p2-browse")

        tap("Guide")
        rule.waitUntil(10_000) { vm.screen == Screen.Guide }
        waitForText("Morning Bulletin")
        shot("p3-guide")
        back()
        rule.waitUntil(10_000) { vm.screen == Screen.Browse }

        tap("Video club")
        rule.waitUntil(10_000) { vm.screen == Screen.Library(MediaSection.VOD) }
        waitForText("The Long Harbour")
        shot("p4-video-club")
        back()
        rule.waitUntil(10_000) { vm.screen == Screen.Browse }

        tap("Search")
        rule.waitUntil(10_000) { vm.screen == Screen.Search }
        rule.runOnUiThread { vm.search!!.search("harbour") }
        rule.runOnUiThread { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1)) }
        waitForText("Harbour Lights")
        shot("p5-search")
        back()
        rule.waitUntil(10_000) { vm.screen == Screen.Browse }

        tap("Settings")
        rule.waitUntil(10_000) { vm.screen is Screen.Settings }
        shot("p6-settings")
    }
}
