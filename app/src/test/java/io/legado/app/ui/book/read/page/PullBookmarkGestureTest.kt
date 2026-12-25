package io.legado.app.ui.book.read.page

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PullBookmarkGestureTest {

    @Test
    fun `bookmark pull distance preserves the old default and accepts overrides`() {
        assertEquals(48, resolvePullBookmarkDistance(0, 8))
        assertEquals(48, resolvePullBookmarkDistance(-1, 8))
        assertEquals(96, resolvePullBookmarkDistance(96, 8))

        val readView = source("app/src/main/java/io/legado/app/ui/book/read/page/ReadView.kt")
        val settings = source(
            "app/src/main/java/io/legado/app/ui/book/read/config/MoreConfigDialog.kt"
        )
        val preferences = source("app/src/main/res/xml/pref_config_read.xml")
        assertTrue(readView.contains("AppConfig.pullBookmarkDistance"))
        assertTrue(settings.contains("PreferKey.pullBookmarkDistance ->"))
        assertTrue(settings.contains("AppConfig.pullBookmarkDistance = it"))
        assertTrue(preferences.contains("android:key=\"pullBookmarkDistance\""))
    }

    @Test
    fun `bookmark pull moves the page with bounded resistance and rebounds`() {
        assertEquals(0f, resolvePullBookmarkPageOffset(-20f, 1000), 0.001f)
        assertEquals(50f, resolvePullBookmarkPageOffset(100f, 1000), 0.001f)
        assertEquals(350f, resolvePullBookmarkPageOffset(1000f, 1000), 0.001f)

        val readView = source("app/src/main/java/io/legado/app/ui/book/read/page/ReadView.kt")
        val move = readView.substringAfter("MotionEvent.ACTION_MOVE ->")
            .substringBefore("MotionEvent.ACTION_UP ->")
        assertTrue(move.contains("setPullBookmarkPageOffset("))
        assertTrue(readView.contains("ValueAnimator.ofFloat(startOffset, 0f)"))
        val pointerChange = readView.substringAfter("//在多点触控时")
            .substringBefore("when (event.actionMasked)")
        assertTrue(pointerChange.contains("resetPullBookmarkGesture(animatePage = false)"))
        assertTrue(pointerChange.indexOf("resetPullBookmarkGesture") <
                pointerChange.indexOf("pageDelegate?.onTouch(event)"))

        val pageOffset = readView.substringAfter("private fun setPullBookmarkPageOffset")
            .substringBefore("fun cancelSelect")
        assertTrue(pageOffset.contains("curPage.translationY = offset"))
        assertFalse(pageOffset.contains("callBack"))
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

        val pageView = source("app/src/main/java/io/legado/app/ui/book/read/page/PageView.kt")
        val indicator = pageView.substringAfter("if (bookmarkIndicatorVisible)")
            .substringBefore("return@forEach")
        assertTrue(indicator.contains("view.setTextIfNotEqual(\" \")"))
        assertFalse(indicator.contains("setCompoundDrawablesRelative"))
        assertFalse(pageView.contains("BookmarkIndicatorSpan"))
    }

    private fun source(relativePath: String): String {
        val userDir = requireNotNull(System.getProperty("user.dir"))
        val root = generateSequence(File(userDir)) { it.parentFile }
            .first { File(it, "app/src/main").isDirectory }
        return File(root, relativePath).readText()
    }
}
