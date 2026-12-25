package io.legado.app.service

import android.app.DownloadManager
import android.app.NotificationManager
import io.legado.app.utils.isPromotableNotificationChannel
import io.legado.app.utils.progressPercent
import io.legado.app.utils.shouldPromoteProgressNotification
import io.legado.app.utils.supportsPromotedNotifications
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LiveUpdateNotificationTest {

    @Test
    fun `promotion requires Android 16 and every eligibility gate`() {
        assertFalse(supportsPromotedNotifications(35))
        assertTrue(supportsPromotedNotifications(36))
        assertTrue(supportsPromotedNotifications(37))

        assertTrue(shouldPromoteProgressNotification(true, true, true, true))
        assertFalse(shouldPromoteProgressNotification(false, true, true, true))
        assertFalse(shouldPromoteProgressNotification(true, false, true, true))
        assertFalse(shouldPromoteProgressNotification(true, true, false, true))
        assertFalse(shouldPromoteProgressNotification(true, true, true, false))
    }

    @Test
    fun `minimum importance channels are not promotable`() {
        assertFalse(isPromotableNotificationChannel(NotificationManager.IMPORTANCE_NONE))
        assertFalse(isPromotableNotificationChannel(NotificationManager.IMPORTANCE_MIN))
        assertTrue(isPromotableNotificationChannel(NotificationManager.IMPORTANCE_LOW))
    }

    @Test
    fun `progress text is bounded and absent without a known total`() {
        assertNull(progressPercent(1, 0))
        assertEquals(0, progressPercent(-1, 100))
        assertEquals(50, progressPercent(50, 100))
        assertEquals(100, progressPercent(101, 100))
    }

    @Test
    fun `only unfinished download states remain promoted`() {
        assertTrue(isActiveDownloadStatus(DownloadManager.STATUS_PENDING))
        assertTrue(isActiveDownloadStatus(DownloadManager.STATUS_PAUSED))
        assertTrue(isActiveDownloadStatus(DownloadManager.STATUS_RUNNING))
        assertFalse(isActiveDownloadStatus(DownloadManager.STATUS_SUCCESSFUL))
        assertFalse(isActiveDownloadStatus(DownloadManager.STATUS_FAILED))
    }

    private fun source(path: String): String {
        return listOf(File(path), File("../$path"))
            .first { it.isFile }
            .readText()
            .replace("\r\n", "\n")
    }
}
