package io.legado.app.ui.book.read

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ReadAloudFloatingBarTest {

    @Test
    fun `bar shows only while reading aloud with the reader menu open`() {
        assertTrue(ReadAloudBarVisibility.shouldShow(true, true))
        assertFalse(ReadAloudBarVisibility.shouldShow(true, false))
        assertFalse(ReadAloudBarVisibility.shouldShow(false, true))
        assertFalse(ReadAloudBarVisibility.shouldShow(false, false))
    }

    private fun projectFile(pathInApp: String): File {
        return listOf(File(pathInApp), File("app/$pathInApp"))
            .firstOrNull { it.isFile }
            ?: error("Missing project file: $pathInApp")
    }

    private fun String.section(start: String, end: String): String =
        substringAfter(start).substringBefore(end)
}
