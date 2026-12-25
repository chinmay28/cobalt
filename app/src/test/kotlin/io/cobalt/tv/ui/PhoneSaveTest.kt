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
import io.cobalt.transfers.Kind
import io.cobalt.transfers.State
import io.cobalt.tv.SaveDialog
import io.cobalt.tv.Screen
import io.cobalt.tv.ShareTest
import io.cobalt.webdav.fake.FakeShare
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.robolectric.annotation.Config

/** Saving to SAND on a phone: a long press saves, a pill records. */
@OptIn(ExperimentalTestApi::class)
@Config(qualifiers = "w411dp-h891dp-port-xxhdpi")
class PhoneSaveTest : AppScenario() {

    private val share = FakeShare()

    @After
    fun stopShare() = share.close()

    private fun tap(text: String) {
        rule.onNode(hasText(text) and hasClickAction()).performClick()
        rule.waitForIdle()
    }

    private fun longPress(text: String) {
        rule.onNode(hasText(text) and hasClickAction()).performTouchInput { longClick() }
        rule.waitForIdle()
    }

    @Test
    fun `a film saved and a channel recorded, from a phone`() {
        portal.serveStreams = true
        waitForText("Set up your first portal")
        rule.runOnUiThread {
            vm.saveProfile(null, ProfileDraft(name = "Living room", portalUrl = portal.url, mac = "00:1A:79:00:00:01"))
            vm.setSaveTo(share.url("Media"), share.password)
        }
        waitForText("Harbour News 24")
        rule.waitUntil(10_000) { vm.shareTest is ShareTest.Ok }

        tap("Settings")
        rule.waitUntil(10_000) { vm.screen is Screen.Settings }
        rule.onNode(hasText("Save and test") and hasClickAction()).performScrollTo()
        shot("p7-save-to-sand")
        back()

        // A long press on a film: the preview, then Download.
        tap("Library")
        rule.waitUntil(10_000) { vm.screen == Screen.Library(MediaSection.VOD) }
        waitForText("The Long Harbour")
        longPress("The Long Harbour")
        rule.waitUntil(10_000) { vm.dialog == SaveDialog.Download }
        rule.waitUntil(20_000) { vm.downloadPlan.value?.let { it.ready && !it.measuring } == true }
        assertEquals(1, vm.downloadPlan.value!!.files.size)
        waitForText("Every file sized.")
        shot("p8-download-preview")
        portal.filmBytesPerSecond = 3_000_000
        tap("Download")

        tap("Downloads")
        rule.waitUntil(10_000) { vm.screen is Screen.Transfers }
        rule.waitUntil(30_000) { vm.transfers.value.any { it.state == State.RUNNING && it.sent > 0 && it.bytesPerSecond > 0 } }
        waitForText("/s")
        quiet()
        shot("p9-downloads")
        rule.waitUntil(120_000) { vm.transfers.value.all { it.state == State.DONE } }
        val path = "/vod/film11.mp4"
        assertArrayEquals(
            FakePortalServer.fileBytes(path, 0, FakePortalServer.fileSize(path) - 1),
            share.file("/Media/Video club/The Long Harbour (2019).mp4"),
        )
        back()

        // Saved again as it is: SAND has it already, and nothing is sent.
        longPress("The Long Harbour")
        rule.waitUntil(10_000) { vm.dialog == SaveDialog.Download }
        rule.waitUntil(20_000) { vm.downloadPlan.value?.let { it.ready && !it.measuring } == true }
        waitForText("☐ Replace existing files")
        tap("Download")
        rule.waitUntil(30_000) { vm.transfers.value.size == 2 && vm.transfers.value.all { it.state == State.DONE } }
        assertEquals(1, vm.transfers.value.count { it.skipped })

        // With the box ticked it is sent again.
        longPress("The Long Harbour")
        rule.waitUntil(10_000) { vm.dialog == SaveDialog.Download }
        rule.waitUntil(20_000) { vm.downloadPlan.value?.let { it.ready && !it.measuring } == true }
        tap("☐ Replace existing files")
        waitForText("☑ Replace existing files")
        tap("Download")
        rule.waitUntil(120_000) { vm.transfers.value.size == 3 && vm.transfers.value.all { it.state == State.DONE } }
        assertEquals(1, vm.transfers.value.count { it.skipped })
        assertEquals(1, vm.transfers.value.count { it.replace })
        back()
        rule.waitUntil(10_000) { vm.screen == Screen.Browse }

        // Watching a channel, the Record pill asks for how long.
        tap("Harbour News 24")
        rule.waitUntil(10_000) { vm.screen == Screen.Player }
        waitForText("● Record")
        tap("● Record")
        rule.waitUntil(10_000) { vm.dialog is SaveDialog.Record }
        waitForText("For how long")
        quiet()
        shot("p10-record")
        tap("30 min")
        tap("● Start recording")
        rule.waitUntil(30_000) { vm.transfers.value.any { it.kind == Kind.LIVE && it.state == State.RUNNING } }
        waitForText("● Recording")
        // Cancelled, a recording is thrown away: nothing of it is left on the share.
        val recording = vm.transfers.value.single { it.kind == Kind.LIVE }
        rule.runOnUiThread { vm.cancelTransfer(recording) }
        rule.waitUntil(60_000) { vm.transfers.value.none { it.active } }
        assertEquals(State.CANCELLED, vm.transfers.value.single { it.kind == Kind.LIVE }.state)
        assertEquals(null, share.file("/Media/Recordings/${recording.path.last()}"))
    }
}
