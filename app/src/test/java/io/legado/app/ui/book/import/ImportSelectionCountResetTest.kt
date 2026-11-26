package io.legado.app.ui.book.import

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ImportSelectionCountResetTest {

    @Test
    fun `successful imports reset selection through adapter callback`() {
        // 远程书导入（ui/book/import/remote）已随 WebDav 一起删除，仅保留本地导入契约
        val localAction = mainAction(
            projectFile("src/main/java/io/legado/app/ui/book/import/local/ImportBookActivity.kt"),
            "\n    private fun alertDirectoryGroup",
        )

        assertTrue(localAction.contains("adapter.selectAll(false)"))
        assertFalse(localAction.contains("adapter.selected.clear()"))
        assertFalse(localAction.contains("adapter.notifyDataSetChanged()"))
    }

    private fun mainAction(file: File, endMarker: String = "\n    private fun"): String {
        val source = file.readText()
        val start = source.indexOf("override fun onClickSelectBarMainAction()")
        val end = source.indexOf(endMarker, start)
        assertTrue(start >= 0)
        assertTrue(end > start)
        return source.substring(start, end)
    }

    private fun projectFile(pathInApp: String): File =
        sequenceOf(File(pathInApp), File("app/$pathInApp"))
            .firstOrNull(File::isFile)
            ?: error("Missing project file: $pathInApp")
}
