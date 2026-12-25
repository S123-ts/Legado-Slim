package io.legado.app.ui.main.bookshelf.style2

import io.legado.app.data.entities.BookGroup
import io.legado.app.ui.widget.recycler.horizontalSwipeDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BookshelfGroupSwipeTest {

    private val groups = listOf(
        BookGroup(groupId = 1, groupName = "First"),
        BookGroup(groupId = 2, groupName = "Second"),
        BookGroup(groupId = 4, groupName = "Third"),
    )

    @Test
    fun `swiping left selects the next visible group`() {
        assertEquals(4L, adjacentBookshelfGroupId(groups, 2, 1))
    }

    @Test
    fun `swiping right selects the previous visible group`() {
        assertEquals(1L, adjacentBookshelfGroupId(groups, 2, -1))
    }

    @Test
    fun `root missing and edge groups leave the gesture to the parent pager`() {
        assertNull(adjacentBookshelfGroupId(groups, BookGroup.IdRoot, 1))
        assertNull(adjacentBookshelfGroupId(groups, 1, -1))
        assertNull(adjacentBookshelfGroupId(groups, 4, 1))
    }

    @Test
    fun `horizontal swipe direction respects paging slop and vertical movement`() {
        assertEquals(1, horizontalSwipeDirection(100, 100, 70, 105, 20))
        assertEquals(-1, horizontalSwipeDirection(100, 100, 130, 95, 20))
        assertEquals(0, horizontalSwipeDirection(100, 100, 85, 100, 20))
        assertEquals(0, horizontalSwipeDirection(100, 100, 70, 140, 20))
    }

    private fun projectFile(pathInApp: String): File {
        return sequenceOf(File(pathInApp), File("app/$pathInApp"))
            .firstOrNull(File::isFile)
            ?: error("Project file not found: $pathInApp")
    }
}
