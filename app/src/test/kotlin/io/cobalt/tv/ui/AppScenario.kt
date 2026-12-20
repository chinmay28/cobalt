package io.cobalt.tv.ui

import android.graphics.Bitmap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.input.key.Key
import androidx.lifecycle.ViewModelProvider
import io.cobalt.profiles.ProfileDraft
import androidx.test.core.app.ApplicationProvider
import io.cobalt.tv.AppViewModel
import io.cobalt.tv.CobaltApp
import io.cobalt.tv.MainActivity
import io.cobalt.tv.Screen
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * The real app under Robolectric on a 1080p TV, against [FakePortalServer].
 * Screens are saved to docs/screenshots. Each scenario is its own class, and
 * the test task forks a JVM per class: an app process starts once, and
 * DataStore and the main dispatcher hold to that.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi")
abstract class AppScenario {

    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    protected val portal = FakePortalServer()

    @After
    fun stop() {
        portal.close()
        ApplicationProvider.getApplicationContext<CobaltApp>().graph.close()
    }

    protected val vm: AppViewModel get() = ViewModelProvider(rule.activity)[AppViewModel::class.java]

    protected fun waitForText(text: String, timeout: Long = 30_000) {
        try {
            rule.waitUntil(timeout) { rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }
        } catch (e: Throwable) {
            shot("failed-${javaClass.simpleName}")
            throw AssertionError("no \"$text\" on ${vm.screen}", e)
        }
    }

    /** The window as drawn, to docs/screenshots/[name].png. */
    protected fun shot(name: String) {
        rule.waitForIdle()
        val dir = System.getProperty("cobalt.screenshots") ?: return
        val view = rule.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { view.draw(android.graphics.Canvas(bitmap)) }
        File(dir).mkdirs()
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** OK on the control showing [text], as the remote would press it. */
    protected fun press(text: String) {
        rule.onNode(hasText(text) and hasClickAction()).performSemanticsAction(SemanticsActions.RequestFocus)
        rule.waitForIdle()
        key(Key.DirectionCenter)
    }

    /** OK on the control a screen reader would call [description]: one drawn as a sign, or one of several with the same word. */
    protected fun pressLabelled(description: String) {
        rule.onNode(hasContentDescription(description) and hasClickAction()).performSemanticsAction(SemanticsActions.RequestFocus)
        rule.waitForIdle()
        key(Key.DirectionCenter)
    }

    protected fun key(key: Key) {
        rule.onRoot().performKeyInput { pressKey(key) }
        rule.waitForIdle()
    }

    /** OK held down on the control showing [text], long enough to be a long press. */
    protected fun hold(text: String) {
        rule.onNode(hasText(text) and hasClickAction()).performSemanticsAction(SemanticsActions.RequestFocus)
        rule.waitForIdle()
        holdOk()
    }

    /** OK held down on whatever has focus. */
    protected fun holdOk() {
        rule.onRoot().performKeyInput {
            keyDown(Key.DirectionCenter)
            advanceEventTime(900)
            keyUp(Key.DirectionCenter)
        }
        rule.waitForIdle()
    }

    /** Waits for the toast to go, so a picture is of the screen and not of the note over it. */
    protected fun quiet() {
        if (vm.toast == null) return
        // The toast clears on the main looper's clock, which stands still here until it is moved on.
        rule.runOnUiThread {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(3_100))
        }
        rule.waitUntil(8_000) { vm.toast == null }
    }

    /**
     * A key of the remote sent the way the device sends it, through the
     * window: what the screen does not take reaches the activity, where
     * ≡ Menu, the Guide key and the digits are.
     */
    protected fun remote(keyCode: Int) {
        rule.runOnUiThread {
            rule.activity.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, keyCode))
            rule.activity.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, keyCode))
        }
        rule.waitForIdle()
    }

    /** Time for what arrives off the main thread, a picture read and drawn, to be on the screen. */
    protected fun settle(millis: Long = 1_500) {
        val until = System.currentTimeMillis() + millis
        while (System.currentTimeMillis() < until) {
            Thread.sleep(100)
            rule.waitForIdle()
        }
    }

    /** The app's long-lived pieces: for a scenario to put something in place before the screen shows it. */
    protected val graph get() = ApplicationProvider.getApplicationContext<CobaltApp>().graph

    /** The remote's Back. */
    protected fun back() {
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }
}
