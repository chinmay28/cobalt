package io.cobalt.tv.ui

import android.view.KeyEvent
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import io.cobalt.player.PlaybackState
import io.cobalt.player.item
import io.cobalt.profiles.ProfileDraft
import io.cobalt.stalker.MediaItem
import io.cobalt.stalker.MediaSection
import io.cobalt.tv.Screen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The video club: a wall of posters, a category, a film to play, a series down
 * to its episodes and from one episode to the next, and what was left part-way.
 */
@OptIn(ExperimentalTestApi::class)
class VideoClubTest : AppScenario() {

    @Test
    fun `browse the video club, play a film, open a series`() {
        waitForText("Set up your first portal")
        rule.runOnUiThread {
            vm.saveProfile(null, ProfileDraft(name = "Living room", portalUrl = portal.url, mac = "00:1A:79:00:00:01"))
        }
        waitForText("Harbour News 24")

        press("Library")
        waitForText("The Long Harbour")
        waitForText("Harbour Lights")
        assertEquals(Screen.Library(MediaSection.VOD), vm.screen)
        // Where the portal has posters, a TV shows them as a wall; a list is one press away, and remembered.
        rule.waitUntil(20_000) { portal.postersSent.get() >= 5 }
        settle()
        assertEquals(null, vm.posterWall)
        val film = vm.library!!.ui.value!!.top.items.first { it.title == "Salt and Iron" }
        shot("11-video-club")
        press("List")
        rule.waitUntil(10_000) { vm.posterWall == false }
        waitForText("Posters")
        shot("29-video-club-list")
        press("Posters")
        rule.waitUntil(10_000) { vm.posterWall == true }
        waitForText("The Long Harbour")

        // Inside a category, Search looks through the whole section; Back returns to the category.
        press("Drama")
        rule.waitUntil(10_000) { vm.library!!.ui.value!!.path == listOf("Drama") }
        press("Search Video club")
        waitForText("Looks through every category")
        press("OK to type")
        rule.onNode(hasSetTextAction()).performTextInput("long")
        rule.onNode(hasSetTextAction()).performImeAction()
        rule.waitUntil(10_000) { vm.library!!.ui.value!!.path == listOf("Drama", "“long”") }
        waitForText("The Long Harbour")
        rule.waitUntil(10_000) { vm.library!!.ui.value!!.top.items.map { it.title } == listOf("The Long Harbour") }
        shot("25-video-club-search")
        back()
        rule.waitUntil(10_000) { vm.library!!.ui.value!!.path == listOf("Drama") }
        waitForText("Harbour Lights")

        // A film plays full screen; Back returns to the list.
        press("The Long Harbour")
        rule.waitUntil(10_000) { vm.screen is Screen.MediaPlayer }
        assertEquals("The Long Harbour", vm.player.state.value.item?.title)
        back()
        rule.waitUntil(10_000) { vm.screen is Screen.Library }
        assertTrue(vm.player.state.value is PlaybackState.Idle)

        // A series opens into seasons, a season into episodes.
        press("Harbour Lights")
        waitForText("Season 2")
        press("Season 1")
        waitForText("Episode 4")
        shot("12-series-episodes")

        // An episode knows what is either side of it, and which series and season it is from.
        press("Episode 2")
        rule.waitUntil(10_000) { vm.screen is Screen.MediaPlayer }
        rule.waitUntil(10_000) { vm.mediaContext.neighbours.next?.title == "Episode 3" }
        assertEquals("Episode 1", vm.mediaContext.neighbours.previous?.title)
        assertEquals("Harbour Lights · Season 1", vm.mediaContext.under)
        waitForText("Harbour Lights · Season 1")
        // ▼ goes to the episodes either side; OK on the next one plays it.
        key(Key.DirectionDown)
        waitForText("Episode 3  ⏭")
        shot("28-next-episode")
        press("Episode 3  ⏭")
        rule.waitUntil(10_000) { vm.player.state.value.item?.title == "Episode 3" }
        rule.waitUntil(10_000) { vm.mediaContext.neighbours.next?.title == "Episode 4" }
        // Channel ▲▼ steps through them too, without the bar.
        remote(KeyEvent.KEYCODE_CHANNEL_DOWN)
        rule.waitUntil(10_000) { vm.player.state.value.item?.title == "Episode 2" }
        remote(KeyEvent.KEYCODE_CHANNEL_UP)
        rule.waitUntil(10_000) { vm.player.state.value.item?.title == "Episode 3" }
        val episode = vm.player.state.value.item as MediaItem
        back()
        rule.waitUntil(10_000) { vm.screen is Screen.Library }
        waitForText("Episode 4")

        // What was left part-way is kept on the device, with where it was left. (Nothing plays
        // in a test, so no position is ever reached: two are put in the book as playing would.)
        val profileId = vm.session!!.profile.id
        rule.runOnUiThread {
            graph.resume.left(profileId, film, positionMs = 61 * 60_000L, lengthMs = 104 * 60_000L, now = 1)
            graph.resume.left(profileId, episode, positionMs = 14 * 60_000L, lengthMs = 42 * 60_000L, under = "Harbour Lights · Season 1", now = 2)
        }
        rule.waitUntil(10_000) { vm.resume.value.size == 2 }
        back()
        waitForText("Season 2")
        back()
        waitForText("The Long Harbour")

        // It is a category of its own, the first, with the last left first.
        press("Continue watching")
        waitForText("Harbour Lights · Season 1")
        waitForText("Episode 3")
        waitForText("Salt and Iron")
        waitForText("28 min left")
        shot("27-continue-watching")

        // Picked from there, an episode still finds its season: the portal is asked.
        press("Episode 3")
        rule.waitUntil(10_000) { vm.screen is Screen.MediaPlayer }
        assertEquals("Episode 3", vm.player.state.value.item?.title)
        assertEquals("Harbour Lights · Season 1", vm.mediaContext.under)
        rule.waitUntil(10_000) { vm.mediaContext.neighbours.next?.title == "Episode 4" }
        assertEquals("Episode 2", vm.mediaContext.neighbours.previous?.title)
        back()
        rule.waitUntil(10_000) { vm.screen is Screen.Library }
        waitForText("Salt and Iron")

        // Other sections are a tab away; Live TV returns to the channels.
        press("Live TV")
        waitForText("Harbour News 24")
        assertEquals(Screen.Browse, vm.screen)
    }
}
