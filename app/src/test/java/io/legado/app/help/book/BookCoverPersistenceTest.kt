package io.legado.app.help.book

import io.legado.app.data.entities.Book
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

class BookCoverPersistenceTest {

    @Test
    fun `only network cover layers are eligible`() {
        val book = Book(
            bookUrl = "https://books.example/book",
            origin = "https://images.example",
            coverUrl = "https://images.example/source.jpg",
            persistedCoverUrl = "/data/user/0/io.legado.app/files/covers/local.cover",
        )
        assertEquals("https://images.example/source.jpg", book.networkCoverForPersistence())
        assertEquals(book.origin, book.networkCoverSourceOrigin())

        book.customCoverUrl = "https://images.example/custom.jpg"
        assertEquals("https://images.example/custom.jpg", book.networkCoverForPersistence())

        book.customCoverUrl = "/data/user/0/com.legado/covers/local.cover"
        assertNull(book.networkCoverForPersistence())
    }

    @Test
    fun `book migration keeps both cover overrides`() {
        val oldBook = Book(
            bookUrl = "old",
            customCoverUrl = "https://images.example/custom.jpg",
            persistedCoverUrl = "/covers/local.cover",
        )

        val migrated = oldBook.migrateTo(Book(bookUrl = "migrated"), emptyList())
        val updated = oldBook.updateTo(Book(bookUrl = "updated"))

        listOf(migrated, updated).forEach { book ->
            assertEquals(oldBook.customCoverUrl, book.customCoverUrl)
            assertEquals(oldBook.persistedCoverUrl, book.persistedCoverUrl)
        }
    }

    @Test
    fun `empty edit does not clear a persisted-only cover`() {
        assertFalse(hasEditedNetworkCover("", null, null))
        assertFalse(hasEditedNetworkCover(null, null, ""))
        assertTrue(hasEditedNetworkCover("https://images.example/new.jpg", null, null))
    }

    @Test
    fun `legacy persisted cover paths are classified conservatively`() {
        val root = Files.createTempDirectory("legacy-persisted-cover").toFile()
        try {
            val legacy = root.resolve("covers/0123456789abcdef0123456789abcdef.cover")
            val book = Book(customCoverUrl = legacy.absolutePath)

            assertTrue(isLegacyPersistedCoverPath(legacy.absolutePath))
            assertFalse(isLegacyPersistedCoverPath(root.resolve("covers/manual.cover").absolutePath))
            assertFalse(isLegacyPersistedCoverPath(root.resolve("other/${legacy.name}").absolutePath))
            assertFalse(isLegacyPersistedCoverPath("https://images.example/covers/${legacy.name}"))

            book.normalizeLegacyPersistedCover()
            assertEquals(legacy.absolutePath, book.persistedCoverUrl)
            assertNull(book.customCoverUrl)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `persistent cover install is content addressed and leaves no part file`() {
        val root = Files.createTempDirectory("book-cover-persistence").toFile()
        try {
            val source = root.resolve("glide-cache-file").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val first = installPersistentCover(source, root.resolve("covers"))
            val second = installPersistentCover(source, root.resolve("covers"))

            assertEquals(first, second)
            assertArrayEquals(source.readBytes(), first.readBytes())
            assertTrue(root.resolve("covers").listFiles()?.none { it.name.endsWith(".part") } == true)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `failed install does not leave a partial cover`() {
        val root = Files.createTempDirectory("book-cover-persistence-failure").toFile()
        try {
            val source = root.resolve("glide-cache-file").apply { writeText("cover") }
            val covers = root.resolve("covers").apply { writeText("not a directory") }

            assertThrows(IOException::class.java) {
                installPersistentCover(source, covers)
            }
            assertFalse(root.walkTopDown().any { it.name.endsWith(".part") })
        } finally {
            root.deleteRecursively()
        }
    }
}
