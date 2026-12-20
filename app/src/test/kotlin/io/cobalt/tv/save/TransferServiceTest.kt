package io.cobalt.tv.save

import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.cobalt.transfers.Kind
import io.cobalt.transfers.Origin
import io.cobalt.transfers.State
import io.cobalt.transfers.TransferJob
import io.cobalt.tv.CobaltApp
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** The service that keeps saving going with the app closed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TransferServiceTest {
    private val app = ApplicationProvider.getApplicationContext<CobaltApp>()

    @After
    fun stop() = app.graph.close()

    private fun job(id: String) = TransferJob(
        id = id, kind = Kind.FILE, title = "The Long Harbour", folder = "Video club", profileId = "nobody",
        origin = Origin.Media("VOD", "11", "The Long Harbour", "film11", "PLAYABLE"),
        path = listOf("Video club", "The Long Harbour.mp4"), createdAt = 1,
    )

    @Test
    fun `it says what is being saved, in the foreground, and goes when nothing is`() {
        // With no share set a job fails at once; one enqueued is active until then.
        app.graph.transfers.enqueue(listOf(job("a")))
        val controller = Robolectric.buildService(TransferService::class.java).create().startCommand(0, 1)
        val service = controller.get()

        val shadow = shadowOf(service)
        assertNotNull(shadow.lastForegroundNotification)
        assertTrue(shadow.lastForegroundNotification.extras.getString("android.title")!!.isNotBlank())
        val manager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        assertEquals("Saving to SAND", manager.getNotificationChannel("saving").name)

        // The job ends (there is nowhere to save to), and after a moment the service stops itself.
        val deadline = System.currentTimeMillis() + 20_000
        while (!shadow.isStoppedBySelf && System.currentTimeMillis() < deadline) {
            shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
            Thread.sleep(50)
        }
        assertTrue(shadow.isStoppedBySelf)
        assertEquals(State.FAILED, app.graph.transfers.jobs.value.single().state)
        assertFalse(app.graph.transfers.jobs.value.single().active)
        controller.destroy()
    }
}
