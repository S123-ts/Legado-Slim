package io.legado.app.ui.widget.recycler

import org.junit.Assert.assertEquals
import org.junit.Test

class HorizontalSwipeDirectionTest {

    @Test
    fun `horizontal swipe direction respects paging slop and vertical movement`() {
        assertEquals(1, horizontalSwipeDirection(100, 100, 70, 105, 20))
        assertEquals(-1, horizontalSwipeDirection(100, 100, 130, 95, 20))
        assertEquals(0, horizontalSwipeDirection(100, 100, 85, 100, 20))
        assertEquals(0, horizontalSwipeDirection(100, 100, 70, 140, 20))
    }

}
