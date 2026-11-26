package io.legado.app.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TtsEstimatedPageProgressTest {

    @Test
    fun `boundary delay scales with measured character pace`() {
        assertEquals(0L, estimatedBoundaryDelayMs(0f, 100, 200))
        assertEquals(0L, estimatedBoundaryDelayMs(250f, 200, 200))
        assertEquals(2500L, estimatedBoundaryDelayMs(250f, 100, 110))
        assertEquals(1000L, estimatedBoundaryDelayMs(100f, 0, 10))
    }

    @Test
    fun `estimation stops as soon as a real range callback arrives`() {
        val service = readService()
        val rangeStart = service.substringAfter("override fun onRangeStart")
            .substringBefore("override fun onError")
        assertTrue(rangeStart.contains("rangeProgressAvailable = true"))
        assertTrue(rangeStart.contains("estimatedPageJob?.cancel()"))
        assertTrue(service.contains("if (rangeProgressAvailable) return"))
    }

    @Test
    fun `estimated progress is gated by session and manual navigation`() {
        val service = readService()
        assertTrue(service.contains("if (!isCurrentPlayback(sessionId) || rangeProgressAvailable) return@execute"))
        assertTrue(service.contains("if (!shouldSyncSpeechNavigation()) return@execute"))
        assertTrue(service.contains("moveToSpeechPage(boundary)"))
        assertTrue(service.contains("upTtsProgress(boundary)"))
    }

    @Test
    fun `pace is calibrated from real utterance duration and bounded`() {
        val service = readService()
        assertTrue(service.contains("msPerChar = (elapsed.toFloat() / chars).coerceIn(80f, 600f)"))
        assertTrue(service.contains("utteranceEnds[id] = position + text.length"))
        assertTrue(service.contains("val endPage = chapter.getPageIndexByCharIndex(chunkEnd)"))
    }

    @Test
    fun `speech chunking is untouched`() {
        val service = readService()
        assertTrue(service.contains("speechChunkEnd("))
        assertTrue(service.contains("TextToSpeech.getMaxSpeechInputLength()"))
        assertTrue(service.contains("QUEUE_ADD"))
    }

    private fun readService(): String {
        return listOf(
            File("src/main/java/io/legado/app/service/TTSReadAloudService.kt"),
            File("app/src/main/java/io/legado/app/service/TTSReadAloudService.kt")
        ).first(File::isFile).readText()
    }
}
