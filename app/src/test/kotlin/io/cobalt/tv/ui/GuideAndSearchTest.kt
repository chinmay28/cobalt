package io.cobalt.tv.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.isFocused
import io.cobalt.player.item
import io.cobalt.profiles.ProfileDraft
import io.cobalt.stalker.Catchup
import io.cobalt.stalker.MediaSection
import io.cobalt.tv.FavouritesBook
import io.cobalt.tv.Screen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import android.os.Looper
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/** Favourites kept on the portal, the guide as a grid and as a channel's day with catch-up, and search. */
@OptIn(ExperimentalTestApi::class)
class GuideAndSearchTest : AppScenario() {

    @Test
    fun `favourites, the guide, catch-up and search`() {
        waitForText("Set up your first portal")
        rule.runOnUiThread {
            vm.saveProfile(null, ProfileDraft(name = "Living room", portalUrl = portal.url, mac = "00:1A:79:00:00:01"))
        }
        waitForText("Harbour News 24")
        waitForText("★ Favourites")
        rule.waitUntil(10_000) { vm.favouriteIds.value == listOf("201") }

        // Hold OK on a channel: a favourite, on the portal too.
        val news = vm.channelsInGenre.value.first { it.name == "Harbour News 24" }
        rule.runOnUiThread { vm.toggleFavourite(news) }
        rule.waitUntil(10_000) { portal.favourites == listOf("201", "101") }
        // The note that says so comes once the portal has answered; then it is waited out.
        rule.waitUntil(10_000) { vm.toast != null }
        quiet()
        press("★ Favourites")
        rule.waitUntil(10_000) { vm.channelsInGenre.value.map { it.name } == listOf("Harbour News 24", "Sport One") }
        assertEquals(FavouritesBook.GENRE_ID, vm.selectedGenreId)
        shot("13-favourites")

        // On a TV the guide opens as a grid: the list's channels down the side, the next hours across.
        press("All")
        rule.waitUntil(10_000) { vm.selectedGenreId == "*" }
        press("Guide")
        rule.waitUntil(10_000) { vm.screen == Screen.Guide }
        rule.waitUntil(10_000) { vm.grid?.ui?.value?.programmes != null }
        assertEquals(null, vm.guideGrid)
        waitForText("Match of the Week")
        waitForText("The Lighthouse Keeper")
        waitForText("Goals Round-up")
        quiet()
        shot("26-guide-grid")

        // Hold OK on a programme is its channel's whole day; the news channels keep three days.
        rule.waitUntil(10_000) { rule.onAllNodes(isFocused()).fetchSemanticsNodes().isNotEmpty() }
        holdOk()
        rule.waitUntil(10_000) { vm.guideGrid == false }
        waitForText("Catch-up: 3 days")
        waitForText("Morning Bulletin")
        quiet()
        shot("14-guide")

        // Yesterday's first programme plays back from the archive.
        press("Yesterday")
        waitForText("00:00 – 01:00")
        press("00:00 – 01:00")
        rule.waitUntil(10_000) { vm.screen is Screen.MediaPlayer }
        val playing = vm.player.state.value.item
        assertTrue("$playing", playing is Catchup)
        waitForText("Catch-up · Harbour News 24")
        shot("15-catch-up")
        back()
        rule.waitUntil(10_000) { vm.screen == Screen.Guide }
        back()
        rule.waitUntil(10_000) { vm.screen == Screen.Browse }

        // Search finds channels, films and series together.
        press("Search")
        rule.waitUntil(10_000) { vm.screen == Screen.Search }
        rule.runOnUiThread { vm.search!!.search("harbour") }
        // The portal is asked once typing pauses: let the pause pass.
        rule.runOnUiThread { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1)) }
        waitForText("The Long Harbour")
        waitForText("Harbour Lights")
        waitForText("Harbour News 24")
        quiet()
        shot("16-search")

        // A series found opens in the series section, at its seasons.
        press("Harbour Lights")
        waitForText("Season 2")
        assertEquals(Screen.Library(MediaSection.SERIES), vm.screen)
    }
}
