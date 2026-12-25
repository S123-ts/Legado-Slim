package io.legado.app.model

import io.legado.app.ui.book.read.page.movedBeyondTouchSlop
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ReplacePreviewTest {

    @Test
    fun `preview position follows the source anchor across replacement and title changes`() {
        assertEquals(
            10,
            resolveReplacePreviewPosition(
                sourceText = "Old\nprefix target suffix",
                sourceTitleLength = 4,
                sourcePosition = 11,
                previewText = "New title\ntarget suffix",
                previewTitleLength = 10,
            )
        )
    }

    @Test
    fun `preview position clamps when replacement removes the source anchor`() {
        assertEquals(
            3,
            resolveReplacePreviewPosition(
                sourceText = "title\nabcdefghij",
                sourceTitleLength = 6,
                sourcePosition = 14,
                previewText = "t\nx",
                previewTitleLength = 2,
            )
        )
    }

    @Test
    fun `two finger candidate uses strict touch slop boundaries`() {
        assertFalse(movedBeyondTouchSlop(0f, 0f, 8f, 8f, 8))
        assertTrue(movedBeyondTouchSlop(0f, 0f, 9f, 0f, 8))
        assertTrue(movedBeyondTouchSlop(0f, 0f, 0f, -9f, 8))
    }

    private fun assertOrder(source: String, vararg expected: String) {
        var position = -1
        expected.forEach { text ->
            val next = source.indexOf(text)
            assertTrue("Missing or out of order: $text", next > position)
            position = next
        }
    }

    private fun source(relativePath: String): String {
        val userDir = requireNotNull(System.getProperty("user.dir"))
        val root = generateSequence(File(userDir)) { it.parentFile }
            .first { File(it, "app/src/main").isDirectory }
        return File(root, relativePath).readText().replace("\r\n", "\n")
    }
}
