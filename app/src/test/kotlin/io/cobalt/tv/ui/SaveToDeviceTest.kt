package io.cobalt.tv.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import io.cobalt.profiles.ProfileDraft
import io.cobalt.stalker.MediaSection
import io.cobalt.transfers.State
import io.cobalt.tv.SaveDialog
import io.cobalt.tv.Screen
import io.cobalt.tv.ShareTest
import io.cobalt.tv.save.SaveKind
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config
import java.io.File

/** Saving to the device itself, from a phone: the folder chosen in Settings, and a film saved into it. */
@OptIn(ExperimentalTestApi::class)
@Config(qualifiers = "w411dp-h891dp-port-xxhdpi")
class SaveToDeviceTest : AppScenario() {

    private fun tap(text: String, scrolledTo: Boolean = false) {
        val node = rule.onNode(hasText(text) and hasClickAction())
        if (scrolledTo) node.performScrollTo()
        node.performClick()
        rule.waitForIdle()
    }

    @Test
    fun `a film saved to this device's Downloads`() {
        portal.serveStreams = true
        waitForText("Set up your first portal")
        rule.runOnUiThread {
            vm.saveProfile(null, ProfileDraft(name = "Living room", portalUrl = portal.url, mac = "00:1A:79:00:00:01"))
        }
        // The wall of categories first; All is every channel.
        waitForText("7 categories")
        tap("All")
        waitForText("Harbour News 24")

        // Settings offers the device's folders beside the share; choosing one tries it and keeps it.
        tap("Settings")
        rule.waitUntil(10_000) { vm.screen is Screen.Settings }
        tap("This device", scrolledTo = true)
        tap("Downloads on this device", scrolledTo = true)
        rule.waitUntil(10_000) { vm.shareTest is ShareTest.Ok }
        waitForText("Saving here")
        val kept = vm.saveTo.value
        assertEquals(SaveKind.FOLDER, kept.kind)
        val dir = File(kept.dir)
        assertEquals("Cobalt TV", dir.name)
        assertTrue((vm.shareTest as ShareTest.Ok).line.contains(dir.path))
        // Trying it out leaves nothing behind.
        assertEquals(emptyList<String>(), dir.list().orEmpty().toList())
        back()

        tap("Library")
        rule.waitUntil(10_000) { vm.screen == Screen.Library(MediaSection.VOD) }
        // The library starts on the wall of the section's categories.
        waitForText("Drama")
        tap("All")
        waitForText("The Long Harbour")
        rule.onNode(hasText("The Long Harbour") and hasClickAction()).performTouchInput { longClick() }
        rule.waitUntil(10_000) { vm.dialog == SaveDialog.Download }
        rule.waitUntil(20_000) { vm.downloadPlan.value?.let { it.ready && !it.measuring } == true }
        tap("Download")
        rule.waitUntil(120_000) { vm.transfers.value.isNotEmpty() && vm.transfers.value.all { it.state == State.DONE } }

        val path = "/vod/film11.mp4"
        val film = File(dir, "Video club/The Long Harbour (2019).mp4")
        assertArrayEquals(FakePortalServer.fileBytes(path, 0, FakePortalServer.fileSize(path) - 1), film.readBytes())
        // Only the film is there: what it was written as on the way is gone.
        assertEquals(listOf(film.name), film.parentFile!!.list()!!.toList())
    }
}
