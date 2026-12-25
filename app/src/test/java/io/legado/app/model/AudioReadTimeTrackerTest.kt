package io.legado.app.model

import io.legado.app.data.entities.ReadRecord
import io.legado.app.data.entities.Book
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AudioReadTimeTrackerTest {

    @Test
    fun `duplicate starts and stops count each playing interval once`() {
        val tracker = AudioReadTimeTracker()
        tracker.setRecord(ReadRecord(bookName = "book", readTime = 100))

        tracker.start(1_000)
        tracker.start(1_500)
        val first = tracker.stop(2_000, 10_000)!!
        assertEquals(1_100L, first.first.readTime)
        assertEquals(1_000L, first.second)
        assertNull(tracker.stop(2_500, 11_000))

        tracker.start(3_000)
        val next = tracker.stop(3_500, 12_000)!!
        assertEquals(1_600L, next.first.readTime)
        assertEquals(500L, next.second)
    }

    @Test
    fun `an active interval remains assigned to its original book`() {
        val tracker = AudioReadTimeTracker()
        tracker.setRecord(ReadRecord(bookName = "first"))
        tracker.start(100)
        tracker.setRecord(ReadRecord(bookName = "second"))

        assertEquals("first", tracker.stop(200, 1_000)?.first?.bookName)
        tracker.start(300)
        assertEquals("second", tracker.stop(450, 2_000)?.first?.bookName)
    }

    @Test
    fun `same title with another author starts a separate record without reassigning the active interval`() {
        val tracker = AudioReadTimeTracker()
        tracker.setRecord(ReadRecord(bookName = "book", author = "A", readTime = 100))
        tracker.start(100)
        tracker.setRecord(ReadRecord(bookName = "book", author = "B", readTime = 500))
        val a = tracker.stop(200, 1_000)!!.first
        assertEquals("A", a.author)
        assertEquals(200L, a.readTime)
        tracker.start(300)
        val b = tracker.stop(450, 2_000)!!.first
        assertEquals("B", b.author)
        assertEquals(650L, b.readTime)
    }

    @Test
    fun `switching book data cannot change the previous authors chapter or cover`() {
        val tracker = AudioReadTimeTracker()
        val original = ReadRecord(bookName = "book", author = "A", lastChapterTitle = "A chapter", coverUrl = "A cover")
        tracker.setRecord(original)
        tracker.start(100)
        val other = Book(bookUrl = "B", name = "book", author = "B",
            durChapterTitle = "B chapter", coverUrl = "B cover")
        tracker.updateSnapshot(other, 9, 50)
        val saved = tracker.stop(200, 1000)!!.first
        assertEquals("A", saved.author)
        assertEquals("A chapter", saved.lastChapterTitle)
        assertEquals("A cover", saved.coverUrl)
    }

    private fun projectFile(pathInApp: String): File {
        return listOf(File(pathInApp), File("app/$pathInApp"))
            .firstOrNull { it.isFile }
            ?: error("Missing project file: $pathInApp")
    }
}
