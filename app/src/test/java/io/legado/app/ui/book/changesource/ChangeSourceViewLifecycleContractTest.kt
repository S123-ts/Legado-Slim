package io.legado.app.ui.book.changesource

import io.legado.app.data.entities.SearchBook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChangeSourceViewLifecycleContractTest {

    @Test
    fun `old source deletion runs once only after migration success`() {
        val source = SearchBook(origin = "old")
        val deleted = mutableListOf<SearchBook>()
        val completion = SourceChangeCompletion(source, deleted::add)

        assertTrue(deleted.isEmpty())
        completion.success()
        completion.success()
        assertEquals(listOf(source), deleted)

        SourceChangeCompletion(null, deleted::add).success()
        assertEquals(listOf(source), deleted)
    }

    @Test
    fun `pending result can be inspected before one-time delivery`() {
        val event = PendingEvent("result")

        assertEquals("result", event.peek())
        assertEquals("result", event.peek())
        assertEquals("result", event.take())
        assertNull(event.peek())
        assertNull(event.take())
    }
}
