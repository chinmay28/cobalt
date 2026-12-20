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

/** An address with no portal behind it. */
@OptIn(ExperimentalTestApi::class)
class PortalNotFoundTest : AppScenario() {

    @Test
    fun `a wrong address is portal not found`() {
        waitForText("Set up your first portal")
        rule.runOnUiThread {
            vm.saveProfile(null, ProfileDraft(name = "Typo", portalUrl = portal.server.url("/nothing/c/").toString(), mac = "00:1A:79:00:00:01"))
        }
        waitForText("No portal at this address")
    }
}
