package io.legado.app.ui.book.read.page

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LongPressParagraphSelectionTest {

    @Test
    fun `paragraph range follows visible page boundaries`() {
        assertEquals(1..3, visibleParagraphRange(2, 6) { it == 0 || it == 3 })
        assertEquals(0..2, visibleParagraphRange(0, 5) { it == 2 })
        assertEquals(2..4, visibleParagraphRange(3, 5) { it == 1 })
        assertEquals(2..2, visibleParagraphRange(2, 5) { it == 1 || it == 2 })
        assertEquals(1..2, selectableParagraphRange(0..3) { it in 1..2 })
        assertEquals(null, selectableParagraphRange(0..1) { false })
    }

    @Test
    fun `paragraph selection starts at the first visible column`() {
        fun indexOf(vararg columns: String?) = firstParagraphSelectionColumnIndex(
            columns.size,
        ) { columns[it] }

        assertEquals(2, indexOf("\u3000", "\u3000", "text"))
        assertEquals(3, indexOf(" ", "\t", "\u00a0", "text"))
        assertEquals(0, indexOf("text"))
        assertEquals(1, indexOf("\u3000", null, "text"))
        assertEquals(0, indexOf("\u3000", "\t"))
        assertEquals(0, indexOf())
    }

    private fun source(relativePath: String): String {
        var current = File(System.getProperty("user.dir") ?: ".").canonicalFile
        repeat(8) {
            val candidate = File(current, relativePath)
            if (candidate.isFile) return candidate.readText()
            current = current.parentFile ?: return@repeat
        }
        error("Project file not found: $relativePath")
    }
}
