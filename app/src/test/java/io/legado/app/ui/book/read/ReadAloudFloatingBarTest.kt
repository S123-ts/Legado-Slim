package io.legado.app.ui.book.read

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadAloudFloatingBarTest {

    @Test
    fun `bar shows only while reading aloud with the reader menu open`() {
        assertTrue(ReadAloudBarVisibility.shouldShow(true, true))
        assertFalse(ReadAloudBarVisibility.shouldShow(true, false))
        assertFalse(ReadAloudBarVisibility.shouldShow(false, true))
        assertFalse(ReadAloudBarVisibility.shouldShow(false, false))
    }
}
