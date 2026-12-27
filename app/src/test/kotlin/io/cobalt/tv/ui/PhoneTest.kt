package io.cobalt.tv.ui

import android.graphics.Bitmap
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.cobalt.tv.CobaltApp
import java.io.ByteArrayOutputStream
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
import io.cobalt.tv.browse.BrowseLevel
import org.junit.Assert.assertEquals
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * The same app on a phone held upright: one column, walls of tiles, a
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
        // A portal opened for the first time starts on the wall of its categories, a tile to each.
        waitForText("7 categories")
        assertEquals(BrowseLevel.WALL, vm.liveLevel)
        rule.onNode(hasText("Sports") and hasClickAction()).assertExists()
        shot("p15-wall")

        // The whole list of them, to find one by name, pin it or hide it.
        tap("Pin & hide")
        waitForText("Live TV categories")
        tapLabelled("Pin Sports")
        rule.waitUntil(10_000) { vm.liveShelf.value.pinned.map { it.title } == listOf("Sports") }
        tapLabelled("Hide Music")
        rule.waitUntil(10_000) { vm.liveShelf.value.hidden.map { it.title } == listOf("Music") }
        quiet()
        shot("p11-categories")
        tap("Done")
        rule.waitUntil(10_000) { vm.categorySheet == null }
        waitForText("6 categories")

        // A tile opens its channels, as tiles; Back is the wall again.
        tap("Sports")
        rule.waitUntil(10_000) { vm.liveLevel == BrowseLevel.LIST && vm.channelsInGenre.value.map { it.name } == listOf("Sport One", "Sport Two HD", "Motor Racing") }
        waitForText("Motor Racing")
        rule.onNode(hasContentDescription("Back to categories") and hasClickAction()).assertExists()
        shot("p16-channel-tiles")
        back()
        rule.waitUntil(10_000) { vm.liveLevel == BrowseLevel.WALL }
        assertEquals(Screen.Browse, vm.screen)
        tap("All")
        waitForText("Harbour News 24")
        // The channels as a list for the asking, and the choice is kept.
        tapLabelled("Show as a list")
        rule.waitUntil(10_000) { vm.channelTiles == false }
        waitForText("Harbour News 24")
        tapLabelled("Show as tiles")
        rule.waitUntil(10_000) { vm.channelTiles == true }
        waitForText("Harbour News 24")

        // The star on a channel's tile is a favourite, without a long press.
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

        // What the channel showed is kept, and is on its tile in place of the logo; and on the tiles of its categories.
        // (Nothing decodes a picture here, so the still is put where the player would put one.)
        val picture = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF2A7FB8.toInt()) }
        val jpeg = ByteArrayOutputStream().also { picture.compress(Bitmap.CompressFormat.JPEG, 60, it) }.toByteArray()
        val watched = vm.channelsInGenre.value.first { it.name == "Harbour News 24" }
        ApplicationProvider.getApplicationContext<CobaltApp>().graph.frames.keep(vm.session!!.profile.id, watched.id, jpeg)
        rule.waitUntil(10_000) { vm.stills.value.keys == setOf(watched.id) }
        rule.waitUntil(10_000) { rule.onAllNodes(hasContentDescription("Last watched on Harbour News 24")).fetchSemanticsNodes().isNotEmpty() }
        rule.onNode(hasContentDescription("Last watched on World Report")).assertDoesNotExist()
        shot("p18-channel-stills")
        back()
        rule.waitUntil(10_000) { vm.liveLevel == BrowseLevel.WALL }
        rule.waitUntil(10_000) { rule.onAllNodes(hasContentDescription("Last watched in All")).fetchSemanticsNodes().isNotEmpty() }
        shot("p19-wall-stills")
        rule.onNode(hasContentDescription("Last watched in News")).assertExists()
        rule.onNode(hasContentDescription("Last watched in Sports")).assertDoesNotExist()
        shot("p19-wall-stills")
        tap("All")
        waitForText("Harbour News 24")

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
        // The library starts on the wall of the section's categories.
        waitForText("Drama")
        assertEquals(BrowseLevel.WALL, vm.mediaLevel)
        shot("p17-library-wall")
        tap("All")
        waitForText("The Long Harbour")
        rule.onNode(hasContentDescription("Back to categories") and hasClickAction()).assertExists()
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
        // Back from a category is the wall; from the wall, live TV.
        back()
        rule.waitUntil(10_000) { vm.mediaLevel == BrowseLevel.WALL }
        assertEquals(Screen.Library(MediaSection.VOD), vm.screen)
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
