package io.legado.app.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 朗读进度落盘节流：纯函数行为 + 节流计时重置点的源码契约（不依赖 Android 框架）。 */
class SpeechProgressSaveThrottleTest {

    @Test
    fun `first progress of a new session saves immediately`() {
        // lastSaveAt = 0 表示本次朗读还没落过盘（服务刚起来 / 刚换章）
        assertTrue(shouldSaveSpeechProgress(now = 0L, lastSaveAt = 0L))
        assertTrue(shouldSaveSpeechProgress(now = 1_000L, lastSaveAt = 0L))
    }

    @Test
    fun `progress inside the interval is skipped`() {
        assertFalse(shouldSaveSpeechProgress(now = 1_000L, lastSaveAt = 1_000L)) // 间隔 0s
        assertFalse(shouldSaveSpeechProgress(now = 5_999L, lastSaveAt = 1_000L)) // 间隔 4.999s
    }

    @Test
    fun `progress at or beyond the interval saves`() {
        assertTrue(shouldSaveSpeechProgress(now = 6_000L, lastSaveAt = 1_000L)) // 间隔 5.000s
        assertTrue(shouldSaveSpeechProgress(now = 6_001L, lastSaveAt = 1_000L)) // 间隔 5.001s
    }

    @Test
    fun `clock going backwards never saves`() {
        // elapsedRealtime 理论单调，但跨线程读到旧值或注入假时钟时不能因此反复落盘
        assertFalse(shouldSaveSpeechProgress(now = 9_000L, lastSaveAt = 10_000L))
        assertFalse(shouldSaveSpeechProgress(now = 0L, lastSaveAt = 1_000L))
    }

    @Test
    fun `interval stays overridable`() {
        assertTrue(shouldSaveSpeechProgress(now = 1_200L, lastSaveAt = 1_000L, interval = 200L))
        assertFalse(shouldSaveSpeechProgress(now = 1_199L, lastSaveAt = 1_000L, interval = 200L))
    }

    @Test
    fun `media progress maps chapter position to milliseconds`() {
        assertEquals(2_500L, estimatedSpeechDurationMs(10, 250f))
        assertEquals(1_250L, estimatedSpeechPositionMs(5, 250f))
        assertEquals(0L, estimatedSpeechPositionMs(-1, 250f))
    }

    @Test
    fun `media progress refresh skips bursts and fires on the first event`() {
        assertTrue(shouldUpdateMediaProgress(now = 0L, last = 0L))
        assertFalse(shouldUpdateMediaProgress(now = 999L, last = 100L))
        assertTrue(shouldUpdateMediaProgress(now = 1_100L, last = 100L))
        assertFalse(shouldUpdateMediaProgress(now = 2_000L, last = 3_000L))
    }

    private fun projectFile(pathInApp: String): String {
        return listOf(File(pathInApp), File("app/$pathInApp"))
            .first { it.isFile }
            .readText()
    }
}
