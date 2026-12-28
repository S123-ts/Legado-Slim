package io.legado.app.ui.book.read.page

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PullBookmarkGestureTest {

    @Test
    fun `bookmark pull distance preserves the old default and accepts overrides`() {
        assertEquals(48, resolvePullBookmarkDistance(0, 8))
        assertEquals(48, resolvePullBookmarkDistance(-1, 8))
        assertEquals(96, resolvePullBookmarkDistance(96, 8))

    }

    @Test
    fun `bookmark pull moves the page with bounded resistance and rebounds`() {
        assertEquals(0f, resolvePullBookmarkPageOffset(-20f, 1000), 0.001f)
        assertEquals(50f, resolvePullBookmarkPageOffset(100f, 1000), 0.001f)
        assertEquals(350f, resolvePullBookmarkPageOffset(1000f, 1000), 0.001f)

    }

    @Test
    fun `only downward vertical pulls are consumed`() {
        assertEquals(
            PullBookmarkGestureState.NONE,
            classifyPullBookmarkGesture(0f, -80f, 8, 48),
        )
        assertEquals(
            PullBookmarkGestureState.NONE,
            classifyPullBookmarkGesture(80f, 40f, 8, 48),
        )
        assertEquals(
            PullBookmarkGestureState.PULLING,
            classifyPullBookmarkGesture(4f, 24f, 8, 48),
        )
        assertEquals(
            PullBookmarkGestureState.READY,
            classifyPullBookmarkGesture(4f, 48f, 8, 48),
        )
    }

    @Test
    fun `bookmark indicator keeps the existing header line metrics`() {
        assertEquals(20, BookmarkIndicatorGeometry.marginRight(12, 12, 4))
        assertEquals(-4, BookmarkIndicatorGeometry.marginRight(0, 0, 4))
        assertEquals(6, BookmarkIndicatorGeometry.top(30, 28, 4, 0))
        assertEquals(8, BookmarkIndicatorGeometry.top(10, 32, 4, 8))

    }

}
