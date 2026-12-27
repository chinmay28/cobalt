package io.cobalt.tv.browse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FramesTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `a still is kept no wider than a tile wants, in the picture's shape`() {
        // The same figures as the page's frames.test.js: the two apps must agree.
        assertEquals(FrameSize(320, 180), frameSize(1920, 1080))
        assertEquals(FrameSize(320, 256), frameSize(720, 576))
        assertEquals("never enlarged", FrameSize(200, 100), frameSize(200, 100))
        assertEquals(FrameSize(320, 1), frameSize(4000, 3))
        assertNull(frameSize(0, 1080))
        assertNull(frameSize(1920, 0))
    }

    @Test
    fun `a picture that is nothing but black is no still`() {
        assertTrue(blank(intArrayOf(0xFF000000.toInt(), 0xFF0A1803.toInt())))
        assertFalse(blank(intArrayOf(0xFF000000.toInt(), 0xFF001900.toInt())))
        assertTrue(blank(intArrayOf()))
    }

    @Test
    fun `a category shows the still of the channel watched last in it`() {
        // The same figures as the page's frames.test.js.
        val lists = mapOf("a" to listOf("all", "news"), "b" to listOf("all", "fav", "sport"), "c" to listOf("all", "sport"), "d" to listOf("films"))
        val of = { id: String -> lists[id].orEmpty() }
        assertEquals(
            "a has no still, and news has nothing else",
            mapOf("all" to "b", "fav" to "b", "sport" to "b", "films" to "d"),
            covers(listOf("a", "gone", "b", "c", "d"), { it != "a" }, of),
        )
        assertEquals(mapOf("all" to "c", "sport" to "c", "fav" to "b"), covers(listOf("c", "b"), { true }, of))
        assertTrue(covers(emptyList(), { true }, of).isEmpty())
        assertTrue(covers(listOf("a", "b"), { false }, of).isEmpty())
    }

    @Test
    fun `stills are kept for each portal, and the newest of them`() {
        var now = 1_000L
        val store = FrameStore(folder.root, limit = 2, clock = { now })
        assertTrue(store.stills("p").value.isEmpty())
        assertTrue(store.keep("p", "a", byteArrayOf(1)))
        now += 1_000
        store.keep("p", "b", byteArrayOf(2))
        store.keep("q", "a", byteArrayOf(9))
        assertEquals(setOf("a", "b"), store.stills("p").value.keys)
        assertEquals(listOf<Byte>(9), store.stills("q").value.getValue("a").file.readBytes().toList())

        now += 1_000
        val before = store.stills("p").value.getValue("a")
        store.keep("p", "a", byteArrayOf(3))
        val after = store.stills("p").value.getValue("a")
        assertTrue("a new still of a channel is told from the old", after != before)
        assertEquals(listOf<Byte>(3), after.file.readBytes().toList())

        now += 1_000
        store.keep("p", "c", byteArrayOf(4))
        assertEquals("the one kept longest ago went", setOf("a", "c"), store.stills("p").value.keys)
        assertFalse(store.keep("p", "", byteArrayOf(1)))
        assertFalse(store.keep("p", "d", byteArrayOf()))
    }

    @Test
    fun `a still kept twice in one moment is still a new one`() {
        val store = FrameStore(folder.root, clock = { 5_000L })
        store.keep("p", "a", byteArrayOf(1))
        val first = store.stills("p").value.getValue("a")
        store.keep("p", "a", byteArrayOf(2))
        assertTrue(store.stills("p").value.getValue("a").kept > first.kept)
    }

    @Test
    fun `stills are there when the app starts again, whatever a portal calls its channels`() {
        val odd = "ch/7:é?*"
        FrameStore(folder.root).keep("portal 1", odd, byteArrayOf(7))
        val again = FrameStore(folder.root).stills("portal 1").value
        assertEquals(setOf(odd), again.keys)
        assertEquals(listOf<Byte>(7), again.getValue(odd).file.readBytes().toList())
        assertTrue("nothing strays outside the portal's own directory", folder.root.listFiles().orEmpty().all { it.isDirectory })
    }

    @Test
    fun `a portal's stills go with it, and no other's`() {
        val store = FrameStore(folder.root)
        store.keep("p", "a", byteArrayOf(1))
        store.keep("q", "a", byteArrayOf(2))
        val gone = store.stills("p").value.getValue("a").file
        store.forget("p")
        assertTrue(store.stills("p").value.isEmpty())
        assertFalse(gone.exists())
        assertTrue(store.stills("q").value.getValue("a").file.exists())
        assertTrue(FrameStore(folder.root).stills("p").value.isEmpty())
    }

    @Test
    fun `a still that cannot be written is not kept, and nothing is thrown`() {
        val inTheWay = File(folder.root, "file").apply { writeText("not a directory") }
        val store = FrameStore(inTheWay)
        assertFalse(store.keep("p", "a", byteArrayOf(1)))
        assertTrue(store.stills("p").value.isEmpty())
    }
}
