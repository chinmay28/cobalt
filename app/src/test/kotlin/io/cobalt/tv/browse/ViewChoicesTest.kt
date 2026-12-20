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
        choices.guideGrid = false
        choices.posterWall = true
        val again = ViewChoices(store)
        assertEquals(false, again.guideGrid)
        assertEquals(true, again.posterWall)
        again.guideGrid = null
        assertNull(ViewChoices(store).guideGrid)
    }
}
