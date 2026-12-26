package io.cobalt.tv.browse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ViewChoicesTest {

    @Test
    fun `a choice never made is null, and one made is kept`() {
        val store = MemoryKeyValue()
        val choices = ViewChoices(store)
        assertNull(choices.guideGrid)
        assertNull(choices.posterWall)
        assertNull(choices.channelTiles)
        choices.channelTiles = false
        choices.guideGrid = false
        choices.posterWall = true
        val again = ViewChoices(store)
        assertEquals(false, again.guideGrid)
        assertEquals(true, again.posterWall)
        assertEquals(false, again.channelTiles)
        again.guideGrid = null
        assertNull(ViewChoices(store).guideGrid)
    }
}
