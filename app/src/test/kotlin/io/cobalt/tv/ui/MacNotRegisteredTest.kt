package io.cobalt.tv.ui

import android.graphics.Bitmap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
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

/** A portal that does not know the MAC says so, and shows the MAC. */
@OptIn(ExperimentalTestApi::class)
class MacNotRegisteredTest : AppScenario() {

    @Test
    fun `an unregistered MAC is shown back to the user`() {
        waitForText("Set up your first portal")
        rule.runOnUiThread {
            vm.saveProfile(null, ProfileDraft(name = "Cabin", portalUrl = portal.url, mac = FakePortalServer.BLOCKED_MAC))
        }
        waitForText("This MAC address isn't registered")
        rule.onNodeWithText("99").assertExists()
        shot("9-mac-not-registered")

        press("Details")
        waitForText("Diagnostics")
        waitForText("stb · get_profile")
        rule.onNodeWithText("block_msg", substring = true).assertExists()
        shot("10-diagnostics")

        back()
        waitForText("This MAC address isn't registered")
    }
}
