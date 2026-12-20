package io.cobalt.tv.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Saving to SAND from a TV: the share set in Settings, a series saved whole
 * after a look at how much that is, and a channel recorded for an hour, all
 * against a share that keeps SAND Harbor's contract.
 */
@OptIn(ExperimentalTestApi::class)
class SaveToSandTest : AppScenario() {

    private val share = FakeShare()

    @After
    fun stopShare() = share.close()

    @Test
    fun `set the share, save a series, record a channel`() {
        portal.serveStreams = true
        waitForText("Set up your first portal")
        rule.runOnUiThread {
            vm.saveProfile(null, ProfileDraft(name = "Living room", portalUrl = portal.url, mac = "00:1A:79:00:00:01"))
        }
        waitForText("Harbour News 24")

        // With nowhere to save to, asking to save says so and offers Settings.
        press("Video club")
        waitForText("Harbour Lights")
        hold("Harbour Lights")
        waitForText("Nowhere to save to yet")
        press("Open Settings")
        rule.waitUntil(10_000) { vm.screen is Screen.Settings }
        assertNull(vm.dialog)

        // The share's address and password, tried against the share as they are kept.
        waitForText("Save to SAND")
        rule.runOnUiThread { vm.setSaveTo(share.url().removePrefix("http://"), "not the password") }
        waitForText("The password for SAND was not accepted")
        rule.runOnUiThread { vm.setSaveTo(share.url(), share.password) }
        rule.waitUntil(10_000) { vm.shareTest is ShareTest.Ok }
        waitForText("SAND answered and the password opens it")
        shot("17-save-to-sand")
        back()
        rule.waitUntil(10_000) { vm.screen == Screen.Library(MediaSection.VOD) }

        // Hold OK on a series: every episode of every season, counted and sized, before anything is sent.
        waitForText("Harbour Lights")
        hold("Harbour Lights")
        rule.waitUntil(10_000) { vm.dialog == SaveDialog.Download }
        rule.waitUntil(20_000) { vm.downloadPlan.value?.let { it.ready && !it.measuring } == true }
        val plan = vm.downloadPlan.value!!
        assertEquals(8, plan.files.size)
        assertEquals(8, plan.sized)
        assertEquals(0, plan.unknown)
        val bytes = (1..2).sumOf { (1..4).sumOf { e -> FakePortalServer.fileSize("/vod/ep$e.mp4") } }
        assertEquals(bytes, plan.bytes)
        waitForText("Download 8 files")
        waitForText("Every file sized.")
        shot("18-download-preview")

        // Back answers no: nothing is queued.
        back()
        assertNull(vm.dialog)
        assertTrue(vm.transfers.value.isEmpty())

        // Download all: the whole list on show, the films and the series in it.
        press("↓ Download all")
        rule.waitUntil(30_000) { vm.downloadPlan.value?.let { it.ready && !it.measuring } == true }
        assertEquals(FakePortalServer.FILMS.size + 8, vm.downloadPlan.value!!.files.size)
        waitForText("Download 12 files")
        shot("19-download-all")

        // Download. The files go one at a time, in the order they were found.
        portal.filmBytesPerSecond = 6_000_000
        press("Download 12 files")
        assertNull(vm.dialog)
        assertEquals(12, vm.transfers.value.size)
        waitForText("Saving 12 files to SAND")

        press("Downloads")
        rule.waitUntil(10_000) { vm.screen is Screen.Transfers }
        rule.waitUntil(60_000) {
            vm.transfers.value.any { it.state == State.DONE } &&
                vm.transfers.value.any { it.state == State.RUNNING && it.sent > 0 && it.bytesPerSecond > 0 }
        }
        // Each download under way shows how fast it is going, and the header adds them up.
        waitForText("/s")
        waitForText("under way at")
        quiet()
        shot("20-downloads")

        // Cancel one that is waiting; the rest arrive whole, byte for byte.
        portal.filmBytesPerSecond = null
        val last = vm.transfers.value.last()
        rule.runOnUiThread { vm.cancelTransfer(last) }
        rule.waitUntil(180_000) { vm.transfers.value.none { it.active } }
        assertEquals(vm.transfers.value.joinToString { "${it.state} ${it.error}" }, 11, vm.transfers.value.count { it.state == State.DONE })
        assertEquals(State.CANCELLED, vm.transfers.value.last().state)
        for ((id, name, year) in FakePortalServer.FILMS) {
            val path = "/vod/film$id.mp4"
            assertArrayEquals(name, FakePortalServer.fileBytes(path, 0, FakePortalServer.fileSize(path) - 1), share.file("/Video club/$name ($year).mp4"))
        }
        for (season in 1..2) for (episode in 1..4) {
            if (season == 2 && episode == 4) continue
            val stored = share.file("/Video club/Harbour Lights/Season $season/Episode $episode.mp4")
            assertNotNull("Season $season Episode $episode", stored)
            val path = "/vod/ep$episode.mp4"
            assertArrayEquals(FakePortalServer.fileBytes(path, 0, FakePortalServer.fileSize(path) - 1), stored)
        }
        assertNull(share.file("/Video club/Harbour Lights/Season 2/Episode 4.mp4"))
        // A film went in several parts, none larger than the share takes.
        val parts = share.partSizes("/Video club/The Long Harbour (2019).mp4")
        assertTrue(parts.toString(), parts.size > 1 && parts.all { it <= share.maxPartSize })

        waitForText("11 saved")
        press("Clear finished")
        rule.waitUntil(10_000) { vm.transfers.value.isEmpty() }
        waitForText("Nothing saved yet")
        back()
        rule.waitUntil(10_000) { vm.screen == Screen.Library(MediaSection.VOD) }

        // Live TV: hold OK while watching, and say for how long.
        press("Live TV")
        waitForText("Harbour News 24")
        press("Harbour News 24")
        rule.waitUntil(10_000) { vm.screen == Screen.Player }
        holdOk()
        rule.waitUntil(10_000) { vm.dialog is SaveDialog.Record }
        waitForText("For how long")
        press("2 h")
        press("+ 15 min")
        waitForText("2 h 15 min")
        quiet()
        shot("21-record")
        press("● Start recording")
        assertNull(vm.dialog)
        rule.waitUntil(30_000) { vm.transfers.value.any { it.kind == Kind.LIVE && it.state == State.RUNNING && it.sent > 0 } }
        val recording = vm.transfers.value.single { it.kind == Kind.LIVE }
        assertEquals(135 * 60_000L, recording.endsAt!! - recording.createdAt)
        assertEquals("Recordings", recording.path.first())
        waitForText("● REC")
        quiet()
        // OK brings the banner back up, for the picture.
        if (rule.onAllNodes(androidx.compose.ui.test.hasText("Hold OK Record", substring = true)).fetchSemanticsNodes().isEmpty()) key(Key.DirectionCenter)
        waitForText("Hold OK Record")
        shot("22-recording")

        // Back at the channel list, the top bar counts what is being saved and opens Downloads.
        repeat(2) { if (vm.screen != Screen.Browse) back() }
        rule.waitUntil(10_000) { vm.screen == Screen.Browse }
        waitForText("↓ 1")
        press("↓ 1")
        rule.waitUntil(10_000) { vm.screen is Screen.Transfers }
        waitForText("Stop and keep")
        back()
        rule.waitUntil(10_000) { vm.screen == Screen.Browse }
        press("Harbour News 24")
        rule.waitUntil(10_000) { vm.screen == Screen.Player }

        // Holding OK again on the channel being recorded offers to stop; what was recorded is kept.
        holdOk()
        waitForText("Keep recording")
        press("■ Stop recording")
        rule.waitUntil(60_000) { vm.transfers.value.none { it.active } }
        assertEquals(State.DONE, vm.transfers.value.single { it.kind == Kind.LIVE }.state)
        val name = recording.path.last()
        assertTrue(share.file("/Recordings/$name")!!.isNotEmpty())
        // A transport stream: it starts on a sync byte.
        assertEquals(0x47.toByte(), share.file("/Recordings/$name")!![0])
    }
}
