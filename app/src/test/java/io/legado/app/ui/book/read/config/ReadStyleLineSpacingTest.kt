package io.legado.app.ui.book.read.config

import org.junit.Assert.assertEquals
import org.junit.Test

class ReadStyleLineSpacingTest {

    @Test
    fun `legacy values keep their effective line spacing`() {
        assertEquals(10, lineSpacingToProgress(0))
        assertEquals(22, lineSpacingToProgress(12))
        assertEquals(30, lineSpacingToProgress(20))
        assertEquals(12, lineSpacingFromProgress(lineSpacingToProgress(12)))
        assertEquals("0.2", lineSpacingDisplayValue(lineSpacingToProgress(12)))
    }

    @Test
    fun `new endpoints map to minus two through plus three`() {
        assertEquals(-10, lineSpacingFromProgress(0))
        assertEquals(40, lineSpacingFromProgress(50))
        assertEquals("-2.0", lineSpacingDisplayValue(0))
        assertEquals("3.0", lineSpacingDisplayValue(50))
    }

    @Test
    fun `progress and config values are clamped`() {
        assertEquals(0, lineSpacingToProgress(-100))
        assertEquals(50, lineSpacingToProgress(100))
        assertEquals(-10, lineSpacingFromProgress(-1))
        assertEquals(40, lineSpacingFromProgress(51))
    }

}
