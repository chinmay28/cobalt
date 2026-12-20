package io.cobalt.tv.ui

import android.os.Looper
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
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

    private fun tapLabelled(description: String) {
        rule.onNode(hasContentDescription(description) and hasClickAction()).performClick()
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

        // The categories: a chip opens the whole list, to find one by name, pin it or hide it.
        tap("Categories")
        waitForText("Live TV categories")
        tapLabelled("Pin Sports")
        rule.waitUntil(10_000) { vm.liveShelf.value.pinned.map { it.title } == listOf("Sports") }
        tapLabelled("Hide Music")
        rule.waitUntil(10_000) { vm.liveShelf.value.hidden.map { it.title } == listOf("Music") }
        quiet()
        shot("p11-categories")
        tap("Done")
        rule.waitUntil(10_000) { vm.categorySheet == null }

        // The star on a channel's row is a favourite, without a long press.
        tapLabelled("Add World Report to favourites")
        rule.waitUntil(10_000) { vm.favouriteIds.value.size == 2 }
        quiet()

        // A tap watches full screen, with the controls a thumb can reach.
        tap("Harbour News 24")
        rule.waitUntil(10_000) { vm.screen == Screen.Player }
        rule.onNode(hasContentDescription("Next channel")).assertExists()
        rule.onNode(hasContentDescription("Pause")).assertExists()
        waitForText("● Record")
        shot("p12-player")
        // Back leaves it playing, small, above the navigation, on every screen that has it.
        back()
        rule.waitUntil(10_000) { vm.screen == Screen.Browse }
        rule.waitUntil(10_000) { rule.onAllNodes(hasContentDescription("Now playing: full screen")).fetchSemanticsNodes().isNotEmpty() }
        shot("p2-browse")

        tap("Guide")
        rule.waitUntil(10_000) { vm.screen == Screen.Guide }
        waitForText("Morning Bulletin")
        rule.onNode(hasContentDescription("Now playing: full screen")).assertExists()
        shot("p3-guide")
        // The grid is there on a phone as well, for whoever asks for it.
        tap("All channels")
        rule.waitUntil(10_000) { vm.guideGrid == true && vm.grid?.ui?.value?.programmes != null }
        waitForText("Market Close")
        shot("p13-guide-grid")
        tap("One channel")
        rule.waitUntil(10_000) { vm.guideGrid == false }
        waitForText("Morning Bulletin")
        back()
        rule.waitUntil(10_000) { vm.screen == Screen.Browse }

        tap("Library")
        rule.waitUntil(10_000) { vm.screen == Screen.Library(MediaSection.VOD) }
        waitForText("The Long Harbour")
        rule.onNode(hasContentDescription("Search Video club") and hasClickAction()).assertExists()
        shot("p4-video-club")
        // A film has the same round controls as a channel: back ten seconds, pause, on thirty.
        tap("The Long Harbour")
        rule.waitUntil(10_000) { vm.screen is Screen.MediaPlayer }
        rule.onNode(hasContentDescription("Back 10 seconds") and hasClickAction()).assertExists()
        rule.onNode(hasContentDescription("On 30 seconds") and hasClickAction()).assertExists()
        rule.waitUntil(10_000) {
            rule.onAllNodes((hasContentDescription("Pause") or hasContentDescription("Play")) and hasClickAction()).fetchSemanticsNodes().isNotEmpty()
        }
        shot("p14-film-player")
        tapLabelled("Back to the list")
        rule.waitUntil(10_000) { vm.screen == Screen.Library(MediaSection.VOD) }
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
