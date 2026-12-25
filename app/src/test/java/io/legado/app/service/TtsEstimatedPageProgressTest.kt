package io.legado.app.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    private fun readService(): String {
        return listOf(
            File("src/main/java/io/legado/app/service/TTSReadAloudService.kt"),
            File("app/src/main/java/io/legado/app/service/TTSReadAloudService.kt")
        ).first(File::isFile).readText()
    }
}
