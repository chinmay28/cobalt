package io.cobalt.tv.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import io.cobalt.player.PlaybackState
import io.cobalt.player.item
import io.cobalt.profiles.ProfileDraft
import io.cobalt.stalker.MediaSection
import io.cobalt.tv.Screen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The video club: a category, a film to play, a series down to its episodes, and back. */
@OptIn(ExperimentalTestApi::class)
class VideoClubTest : AppScenario() {

    @Test
    fun `browse the video club, play a film, open a series`() {
        waitForText("Set up your first portal")
        rule.runOnUiThread {
            vm.saveProfile(null, ProfileDraft(name = "Living room", portalUrl = portal.url, mac = "00:1A:79:00:00:01"))
        }
        waitForText("Harbour News 24")

        press("Video club")
        waitForText("The Long Harbour")
        waitForText("Harbour Lights")
        assertEquals(Screen.Library(MediaSection.VOD), vm.screen)
        shot("11-video-club")

        // A film plays full screen; Back returns to the list.
        press("The Long Harbour")
        rule.waitUntil(10_000) { vm.screen is Screen.MediaPlayer }
        assertEquals("The Long Harbour", vm.player.state.value.item?.title)
        back()
        rule.waitUntil(10_000) { vm.screen is Screen.Library }
        assertTrue(vm.player.state.value is PlaybackState.Idle)

        // A series opens into seasons, a season into episodes; Back climbs out.
        press("Harbour Lights")
        waitForText("Season 2")
        press("Season 1")
        waitForText("Episode 4")
        shot("12-series-episodes")
        back()
        waitForText("Season 2")
        back()
        waitForText("The Long Harbour")

        // Other sections are a tab away; Live TV returns to the channels.
        press("Live TV")
        waitForText("Harbour News 24")
        assertEquals(Screen.Browse, vm.screen)
    }
}
