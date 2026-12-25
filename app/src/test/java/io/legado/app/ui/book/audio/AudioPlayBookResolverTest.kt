package io.legado.app.ui.book.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AudioPlayBookResolverTest {

    @Test
    fun `existing audio screen is reused for notification and task entry`() {
        assertTrue(shouldReuseCurrentAudioPlay(null, "book-a"))
        assertTrue(shouldReuseCurrentAudioPlay("book-a", "book-a"))
        assertFalse(shouldReuseCurrentAudioPlay("book-b", "book-a"))
        assertFalse(shouldReuseCurrentAudioPlay("book-a", null))
    }

    @Test
    fun `requested book is loaded instead of another cached book`() {
        val cachedBook = TestBook("book-b")
        val databaseBook = TestBook("book-a")

        val result = resolveAudioPlayBook(
            requestedBookUrl = "book-a",
            cachedBook = cachedBook,
            bookUrlOf = TestBook::bookUrl,
            findBook = { databaseBook },
        )

        assertSame(databaseBook, result)
    }

    @Test
    fun `matching cached book avoids database lookup`() {
        val cachedBook = TestBook("book-a")
        var databaseLookupCount = 0

        val result = resolveAudioPlayBook(
            requestedBookUrl = "book-a",
            cachedBook = cachedBook,
            bookUrlOf = TestBook::bookUrl,
            findBook = {
                databaseLookupCount++
                TestBook("book-a")
            },
        )

        assertSame(cachedBook, result)
        assertEquals(0, databaseLookupCount)
    }

    @Test
    fun `notification restore without extras uses current cached book`() {
        val cachedBook = TestBook("book-a")

        val result = resolveAudioPlayBook(
            requestedBookUrl = null,
            cachedBook = cachedBook,
            bookUrlOf = TestBook::bookUrl,
            findBook = { error("database lookup should not run") },
        )

        assertSame(cachedBook, result)
    }

    @Test
    fun `missing requested book never falls back to another cached book`() {
        val result = resolveAudioPlayBook(
            requestedBookUrl = "book-a",
            cachedBook = TestBook("book-b"),
            bookUrlOf = TestBook::bookUrl,
            findBook = { null },
        )

        assertNull(result)
    }

    private fun projectFile(pathInApp: String): File {
        return sequenceOf(File(pathInApp), File("app/$pathInApp"))
            .firstOrNull(File::isFile)
            ?: error("Project file not found: $pathInApp")
    }

    private data class TestBook(val bookUrl: String)
}
