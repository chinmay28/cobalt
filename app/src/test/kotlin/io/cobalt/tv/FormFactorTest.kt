package io.cobalt.tv

import android.content.pm.PackageManager
import android.content.res.Configuration
import androidx.compose.ui.unit.dp
import io.cobalt.tv.ui.seekTarget
import io.cobalt.tv.ui.swipeStep
import io.cobalt.tv.ui.theme.Layout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FormFactorTest {
    private val phone = setOf(PackageManager.FEATURE_TOUCHSCREEN)
    private fun of(mode: Int, features: Set<String>) = FormFactor.of(mode, features::contains)

    @Test
    fun `a phone is touch`() {
        assertEquals(FormFactor.TOUCH, of(Configuration.UI_MODE_TYPE_NORMAL, phone))
    }

    @Test
    fun `TV mode is a TV, touchscreen or not`() {
        assertEquals(FormFactor.TV, of(Configuration.UI_MODE_TYPE_TELEVISION, phone))
        assertEquals(FormFactor.TV, of(Configuration.UI_MODE_TYPE_TELEVISION, emptySet()))
    }

    @Test
    fun `leanback or Fire TV is a TV even outside TV mode`() {
        assertEquals(FormFactor.TV, of(Configuration.UI_MODE_TYPE_NORMAL, phone + PackageManager.FEATURE_LEANBACK))
        assertEquals(FormFactor.TV, of(Configuration.UI_MODE_TYPE_NORMAL, phone + FormFactor.FIRE_TV))
    }

    @Test
    fun `no touchscreen is a TV`() {
        assertEquals(FormFactor.TV, of(Configuration.UI_MODE_TYPE_NORMAL, emptySet()))
    }
}

class LayoutTest {
    @Test
    fun `a phone either way up is compact`() {
        assertTrue(Layout.of(FormFactor.TOUCH, 411.dp, 891.dp).compact)
        assertTrue(Layout.of(FormFactor.TOUCH, 891.dp, 411.dp).compact)
    }

    @Test
    fun `a tablet sideways is not`() {
        val tablet = Layout.of(FormFactor.TOUCH, 1280.dp, 800.dp)
        assertFalse(tablet.compact)
        assertTrue(tablet.touch)
    }

    @Test
    fun `a TV never is, whatever it reports`() {
        val tv = Layout.of(FormFactor.TV, 640.dp, 360.dp)
        assertFalse(tv.compact)
        assertFalse(tv.touch)
        assertEquals(Layout.Tv, tv)
    }

    @Test
    fun `the edges are wide`() {
        assertFalse(Layout.of(FormFactor.TOUCH, Layout.MIN_WIDE_WIDTH, Layout.MIN_WIDE_HEIGHT).compact)
    }
}

class GestureTest {
    @Test
    fun `a short swipe is no step`() {
        assertEquals(0, swipeStep(-50f, 1000f))
        assertEquals(0, swipeStep(99f, 1000f))
        assertEquals(0, swipeStep(-500f, 0f))
    }

    @Test
    fun `up is the next channel, down the previous`() {
        assertEquals(1, swipeStep(-100f, 1000f))
        assertEquals(-1, swipeStep(300f, 1000f))
    }

    @Test
    fun `a tap on the bar seeks in proportion`() {
        assertEquals(30_000L, seekTarget(250f, 1000f, 120_000))
        assertEquals(0L, seekTarget(-10f, 1000f, 120_000))
        assertEquals(120_000L, seekTarget(1200f, 1000f, 120_000))
    }

    @Test
    fun `nothing to seek in, or nowhere to tap`() {
        assertEquals(0L, seekTarget(100f, 0f, 120_000))
        assertEquals(0L, seekTarget(100f, 1000f, 0))
    }
}
