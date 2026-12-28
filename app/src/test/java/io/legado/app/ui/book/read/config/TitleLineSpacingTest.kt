package io.legado.app.ui.book.read.config

import io.legado.app.help.config.ReadBookConfig
import io.legado.app.utils.GSON
import io.legado.app.utils.fromJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TitleLineSpacingTest {

    @Test
    fun legacyConfigDefaultsToFontLineHeight() {
        val config = GSON.fromJsonObject<ReadBookConfig.Config>("{}").getOrThrow()

        assertEquals(0, config.titleLineSpacingExtra)
        assertEquals(0, config.toMap()["titleLineSpacingExtra"])
    }

    @Test
    fun spacingSurvivesJsonRoundTrip() {
        val config = ReadBookConfig.Config(titleLineSpacingExtra = 20)
        val restored = GSON.fromJsonObject<ReadBookConfig.Config>(
            GSON.toJson(config)
        ).getOrThrow()

        assertEquals(20, restored.titleLineSpacingExtra)
    }

    @Test
    fun spacingMapsToTheMinusTwoThroughPlusThreeRange() {
        assertEquals(20, titleLineSpacingToProgress(0))
        assertEquals(-20, titleLineSpacingFromProgress(0))
        assertEquals(30, titleLineSpacingFromProgress(50))
        assertEquals("-2.0", titleLineSpacingDisplayValue(0))
        assertEquals("3.0", titleLineSpacingDisplayValue(50))
    }

    @Test
    fun spacingValuesAreClamped() {
        assertEquals(0, titleLineSpacingToProgress(-100))
        assertEquals(50, titleLineSpacingToProgress(100))
        assertEquals(-20, titleLineSpacingFromProgress(-1))
        assertEquals(30, titleLineSpacingFromProgress(51))
    }


}
