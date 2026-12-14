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

    @Test
    fun `playback state uses chapter position and media seek is implemented`() {
        val service = projectFile("src/main/java/io/legado/app/service/BaseReadAloudService.kt")
        assertTrue(
            service.contains(
                ".setState(state, mediaPositionMs(readAloudChapterStart.coerceAtLeast(0)), 1f)"
            )
        )
        assertTrue(service.contains("override fun onSeekTo(pos: Long)"))
        assertTrue(
            service.contains(
                ".putLong(MediaMetadataCompat.METADATA_KEY_DURATION, mediaDurationMs())"
            )
        )
    }

    @Test
    fun `throttled save keeps the monotonic clock and a volatile timestamp`() {
        val service = projectFile("src/main/java/io/legado/app/service/BaseReadAloudService.kt")
        val progressBody = service
            .substringAfter("fun upTtsProgress(progress: Int, estimated: Boolean = false)")
            .substringBefore("private fun prevP()")

        // 节流判断走纯函数，时钟必须是 elapsedRealtime（系统校时不影响节流）
        assertTrue(
            progressBody.contains(
                "shouldSaveSpeechProgress(SystemClock.elapsedRealtime(), lastProgressSaveAt)"
            )
        )
        // 估算推进只做视觉，不能落盘污染"听哪读到哪"的位置
        assertTrue(
            "估算推进必须跳过落盘",
            progressBody.contains("if (!estimated &&")
        )
        // 时间戳在 TTS 回调线程写、主线程(pause/onDestroy)也写，必须 @Volatile
        val fieldIndex = service.indexOf("private var lastProgressSaveAt = 0L")
        assertTrue("节流时间戳字段应存在", fieldIndex > 0)
        assertTrue(
            "节流时间戳必须紧邻 @Volatile 注解",
            service.substring(0, fieldIndex).trimEnd().endsWith("@Volatile")
        )
    }

    @Test
    fun `saving resets the throttle inside saveSpeechProgress so pause also restarts it`() {
        val service = projectFile("src/main/java/io/legado/app/service/BaseReadAloudService.kt")
        val saveBody = service.substringAfter("private fun saveSpeechProgress()")
            .substringBefore("private fun effectiveChapterSize()")
        val resetAt = saveBody.indexOf("lastProgressSaveAt = SystemClock.elapsedRealtime()")
        val uploadAt = saveBody.indexOf("ReadBook.uploadProgress(")

        assertTrue("落盘必须重置节流计时", resetAt >= 0)
        assertTrue("重置点要在真正写库之前", uploadAt > resetAt)

        // 暂停与销毁都调用同一个保存方法，因此「暂停主动保存」后计时自然重置
        val pauseBody = service.substringAfter("open fun pauseReadAloud(")
            .substringBefore("open fun resumeReadAloud()")
        assertTrue(pauseBody.contains("saveSpeechProgress()"))
        val destroyBody = service.substringAfter("override fun onDestroy()")
            .substringBefore("override fun onStartCommand(")
        assertTrue(destroyBody.contains("saveSpeechProgress()"))
    }

    private fun projectFile(pathInApp: String): String {
        return listOf(File(pathInApp), File("app/$pathInApp"))
            .first { it.isFile }
            .readText()
    }
}
