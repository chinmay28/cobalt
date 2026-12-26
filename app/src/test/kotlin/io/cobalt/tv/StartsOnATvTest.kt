package io.cobalt.tv

import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The app's model, made the way a Fire TV makes it: on the main thread, from
 * the activity's onStart, with no coroutine around it. What it launches then
 * runs at once, inside its constructor, so nothing it launches may read a
 * property that is not there yet. On a phone, and on Android 13 and later,
 * the model is first asked for from inside a coroutine, which puts those
 * launches off until the constructor is over, and hides such a mistake.
 *
 * What a coroutine throws is not thrown to whoever made the model: it goes to
 * the thread's handler, which on a device ends the app and under test only
 * prints. So the handler here keeps it, for the test to fail on.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class StartsOnATvTest {
    private val app = ApplicationProvider.getApplicationContext<CobaltApp>()
    private val thrown = mutableListOf<Throwable>()
    private var before: Thread.UncaughtExceptionHandler? = null

    @Before
    fun keep() {
        before = Thread.currentThread().uncaughtExceptionHandler
        Thread.currentThread().setUncaughtExceptionHandler { _, e -> thrown += e }
    }

    @After
    fun stop() {
        Thread.currentThread().uncaughtExceptionHandler = before
        app.graph.close()
    }

    @Test
    fun `the model starts when nothing is around it to put its work off`() {
        val vm = AppViewModel(app)
        assertEquals("what starting the model threw", emptyList<Throwable>(), thrown)
        assertEquals(Screen.Profiles, vm.screen)
    }
}
