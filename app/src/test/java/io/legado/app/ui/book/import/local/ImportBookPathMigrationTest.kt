package io.legado.app.ui.book.import.local

import io.legado.app.model.localBook.isMissingLocalBookFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.CancellationException

class ImportBookPathMigrationTest {

    @Test
    fun `automatic restore only handles confirmed missing files`() {
        assertTrue(isMissingLocalBookFile(true, false, FileNotFoundException()))
        assertTrue(
            isMissingLocalBookFile(
                true,
                false,
                IllegalArgumentException(
                    "Failed to determine if child is child of parent: " +
                            "java.io.FileNotFoundException: Missing file for child"
                )
            )
        )
        assertFalse(isMissingLocalBookFile(true, false, IllegalArgumentException()))
        assertFalse(isMissingLocalBookFile(true, false, IOException()))
        assertFalse(isMissingLocalBookFile(true, false, SecurityException()))
        assertFalse(isMissingLocalBookFile(false, false, CancellationException()))
        assertTrue(isMissingLocalBookFile(false, false, IOException()))
        assertFalse(isMissingLocalBookFile(false, true, FileNotFoundException()))
    }

    @Test
    fun `local scan matches shelf files without per-file queries`() {
        val shelfFiles = ImportBookShelfFiles(
            fileNames = listOf("book.txt"),
            alternateOrigins = listOf(
                "loc_book::ARCHIVE.ZIP",
                "webDav::https://example.com/books/remote.epub",
            ),
        )

        assertTrue("book.txt" in shelfFiles)
        assertTrue("archive.zip" in shelfFiles)
        assertTrue("remote.epub" in shelfFiles)
        assertFalse("BOOK.TXT" in shelfFiles)
        assertFalse("missing.txt" in shelfFiles)

        val importBook = readProjectFile(
            "src/main/java/io/legado/app/ui/book/import/local/ImportBook.kt"
        )
        val viewModel = readProjectFile(
            "src/main/java/io/legado/app/ui/book/import/local/ImportBookViewModel.kt"
        )
        assertFalse(importBook.contains("LocalBook.isOnBookShelf"))
        assertFalse(viewModel.contains("private var shelfFiles"))
        assertTrue(viewModel.contains("appDb.bookDao.localBookFileNames"))
        assertTrue(viewModel.contains("appDb.bookDao.localBookAlternateOrigins"))
    }

    private fun readProjectFile(pathInApp: String): String {
        val file = sequenceOf(File(pathInApp), File("app/$pathInApp"))
            .firstOrNull(File::isFile)
        requireNotNull(file) { "Project file not found: $pathInApp" }
        return file.readText()
    }
}
