package io.legado.app.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AudioSkipPolicyTest {

    @Test
    fun unknownDurationDisablesSkipping() {
        assertNull(resolveAudioSkipWindow(-1L, introSeconds = 30, outroSeconds = 30))
        assertNull(resolveAudioSkipWindow(0L, introSeconds = 30, outroSeconds = 30))
    }

    @Test
    fun shortAudioKeepsTheWholeChapterPlayable() {
        assertNull(resolveAudioSkipWindow(65_000L, introSeconds = 30, outroSeconds = 30))
    }

    @Test
    fun validDurationReturnsSafeIntroAndOutroBoundaries() {
        assertEquals(
            AudioSkipWindow(introEndMs = 30_000L, outroStartMs = 100_000L),
            resolveAudioSkipWindow(120_000L, introSeconds = 30, outroSeconds = 20),
        )
        assertEquals(
            AudioSkipWindow(introEndMs = 30_000L, outroStartMs = 35_001L),
            resolveAudioSkipWindow(65_001L, introSeconds = 30, outroSeconds = 30),
        )
    }

    private fun projectFile(pathInApp: String): File {
        return listOf(File(pathInApp), File("app/$pathInApp"))
            .firstOrNull { it.isFile }
            ?: error("Missing project file: $pathInApp")
    }
}
