package io.cobalt.tv.ui

import android.graphics.Bitmap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.input.key.Key
import androidx.lifecycle.ViewModelProvider
import io.cobalt.profiles.ProfileDraft
import androidx.test.core.app.ApplicationProvider
import io.cobalt.tv.AppViewModel
import io.cobalt.tv.CobaltApp
import io.cobalt.tv.MainActivity
import io.cobalt.tv.Screen
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Set up a portal, browse, watch, come back. */
@OptIn(ExperimentalTestApi::class)
class WalkthroughTest : AppScenario() {

    @Test
    fun `set up a portal, browse, watch and come back`() {
        waitForText("Set up your first portal")
        shot("1-profiles-empty")

        press("Add a portal")
        waitForText("Save and open")
        // Saving empty marks every field that needs fixing.
        press("Save and open")
        rule.onAllNodes(hasText("Required")).fetchSemanticsNodes().let { assertTrue(it.isNotEmpty()) }
        rule.onNodeWithText("Twelve hex digits, like 00:1A:79:12:34:56").assertExists()
        shot("2-editor-errors")

        // The MAC keypad.
        press("OK to enter")
        waitForText("Enter the MAC address")
        "000001".forEach { press(it.toString()) }
        shot("3-mac-keypad")
        press("Done")
        waitForText("00:1A:79:00:00:01")

        // Save a portal pointed at the fake, and it opens.
        rule.runOnUiThread { vm.saveProfile(null, ProfileDraft(name = "Living room", portalUrl = portal.url, mac = "00:1A:79:00:00:01", model = "MAG254")) }
        waitForText("Harbour News 24")
        waitForText("Match of the Week")
        shot("4-browse")

        // A genre, by the remote: focus picks it, OK moves to its channels.
        press("Sports")
        rule.waitUntil(10_000) { vm.channelsInGenre.value.map { it.name } == listOf("Sport One", "Sport Two HD", "Motor Racing") }
        press("News")
        rule.waitUntil(10_000) { vm.channelsInGenre.value.any { it.name == "World Report" } }
        waitForText("Business Today")
        shot("5-browse-news")

        // OK on a channel watches it full screen.
        press("World Report")
        rule.waitUntil(10_000) { vm.screen == Screen.Player }
        assertEquals("World Report", vm.player.channel?.name)
        shot("6-player")

        // Up is the next channel in the genre.
        key(Key.DirectionUp)
        rule.waitUntil(5_000) { vm.player.channel?.name == "Business Today" }

        // Back hides the banner, then returns to the list, on the channel playing.
        back()
        back()
        rule.waitUntil(10_000) { vm.screen == Screen.Browse }
        rule.waitUntil(10_000) {
            rule.onAllNodes(isFocused() and hasText("Business Today")).fetchSemanticsNodes().isNotEmpty()
        }
        shot("7-browse-playing")

        press("Settings")
        waitForText("Video decoding")
        shot("8-settings")
        assertEquals("Business Today", vm.player.channel?.name)
    }
}
