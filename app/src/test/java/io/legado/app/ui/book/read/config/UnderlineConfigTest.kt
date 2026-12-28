package io.legado.app.ui.book.read.config

import io.legado.app.help.config.ReadBookConfig
import io.legado.app.help.config.DEFAULT_UNDERLINE_WIDTH
import io.legado.app.help.config.MAX_UNDERLINE_WIDTH
import io.legado.app.help.config.MIN_UNDERLINE_WIDTH
import io.legado.app.help.config.normalizeUnderlineConfigs
import io.legado.app.help.config.parseReadConfigArray
import io.legado.app.help.config.parseReadConfigObject
import io.legado.app.help.config.underlineConfigReferencesChanged
import io.legado.app.help.config.UNDERLINE_MODE_DOUBLE
import io.legado.app.help.config.UNDERLINE_MODE_SOLID
import io.legado.app.help.config.UNDERLINE_MODE_WAVY
import io.legado.app.ui.book.read.page.entities.underlineRenderBottom
import io.legado.app.utils.GSON
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UnderlineConfigTest {

    @Test
    fun `underline width keeps the requested range and default`() {
        assertEquals(0f, MIN_UNDERLINE_WIDTH, 0.001f)
        assertEquals(1f, DEFAULT_UNDERLINE_WIDTH, 0.001f)
        assertEquals(10f, MAX_UNDERLINE_WIDTH, 0.001f)
    }

    @Test
    fun `legacy boolean underline survives object and array imports`() {
        val enabled = parseReadConfigObject("""{"underline":true}""").getOrThrow()
        val disabled = parseReadConfigArray("""[{"underline":false}]""").getOrThrow().single()

        assertEquals(1, enabled.underlineMode)
        assertEquals(0, disabled.underlineMode)
    }

    @Test
    fun `new underline fields round trip and stay in map export`() {
        val config = ReadBookConfig.Config(
            underlineMode = 5,
            underlineColor = 0x00112233,
            underlineColorSet = true,
            underlineWidth = 4.5f,
            underlineDistance = 12.5f,
            underlineBodyEnabled = false,
            underlineTitleEnabled = true,
            underlineConfigVersion = 1
        )
        val restored = parseReadConfigObject(GSON.toJson(config)).getOrThrow()

        assertEquals(config.underlineMode, restored.underlineMode)
        assertEquals(config.underlineColor, restored.underlineColor)
        assertEquals(config.underlineWidth, restored.underlineWidth, 0.001f)
        assertEquals(config.underlineDistance, restored.underlineDistance, 0.001f)
        assertFalse(restored.underlineBodyEnabled)
        assertTrue(restored.underlineTitleEnabled)
        assertEquals(4.5f, config.toMap()["underlineWidth"])
        assertEquals(12.5f, config.toMap()["underlineDistance"])
    }

    @Test
    fun `legacy styles become one shared fixed-distance config`() {
        val enabled = ReadBookConfig.Config(underlineMode = 2)
        val disabled = ReadBookConfig.Config()

        normalizeUnderlineConfigs(listOf(enabled, disabled))

        assertEquals(2, enabled.underlineMode)
        assertEquals(2, disabled.underlineMode)
        assertEquals(1f, enabled.underlineWidth, 0.001f)
        assertEquals(4f, enabled.underlineDistance, 0.001f)
        assertTrue(enabled.underlineBodyEnabled)
        assertTrue(enabled.underlineTitleEnabled)
        assertEquals(1, enabled.underlineConfigVersion)
    }

    @Test
    fun `new values are clamped while preserving transparent color`() {
        val first = ReadBookConfig.Config(
            underlineColor = 0,
            underlineColorSet = true,
            underlineWidth = 99f,
            underlineDistance = -4f,
            underlineBodyEnabled = false,
            underlineConfigVersion = 1
        )
        val second = ReadBookConfig.Config()

        normalizeUnderlineConfigs(listOf(first, second))

        assertEquals(10f, first.underlineWidth, 0.001f)
        assertEquals(0f, first.underlineDistance, 0.001f)
        assertTrue(first.underlineColorSet)
        assertFalse(second.underlineBodyEnabled)
        assertTrue(second.underlineColorSet)
    }

    @Test
    fun `zero underline width is preserved for normalized new configs`() {
        val config = ReadBookConfig.Config(
            underlineMode = UNDERLINE_MODE_SOLID,
            underlineWidth = 0f,
            underlineConfigVersion = 1
        )

        normalizeUnderlineConfigs(listOf(config))

        assertEquals(0f, config.underlineWidth, 0.001f)
    }

    @Test
    fun `selected imported style is the global source`() {
        val existing = ReadBookConfig.Config(
            underlineMode = 1,
            underlineWidth = 2f,
            underlineConfigVersion = 1
        )
        val imported = ReadBookConfig.Config(
            underlineMode = 5,
            underlineWidth = 6f,
            underlineConfigVersion = 1
        )

        normalizeUnderlineConfigs(listOf(existing, imported), legacyIndex = 1)

        assertEquals(5, existing.underlineMode)
        assertEquals(6f, existing.underlineWidth, 0.001f)
        assertEquals(5, imported.underlineMode)
    }

    @Test
    fun `replacing an already normalized style invalidates the source snapshot`() {
        val old = ReadBookConfig.Config(underlineConfigVersion = 1)
        val replacement = ReadBookConfig.Config(underlineConfigVersion = 1)

        assertFalse(underlineConfigReferencesChanged(listOf(old), listOf(old)))
        assertTrue(underlineConfigReferencesChanged(listOf(old), listOf(replacement)))
    }

    @Test
    fun `render bounds include configured underline distance and double stroke`() {
        assertEquals(
            21f,
            underlineRenderBottom(
                mode = UNDERLINE_MODE_SOLID,
                baseline = 16f,
                distancePx = 4f,
                strokeWidthPx = 2f,
                oneDpPx = 1f,
                waveAmplitudePx = 2f,
            ),
            0.001f
        )
        assertEquals(
            23f,
            underlineRenderBottom(
                mode = UNDERLINE_MODE_DOUBLE,
                baseline = 16f,
                distancePx = 4f,
                strokeWidthPx = 2f,
                oneDpPx = 1f,
                waveAmplitudePx = 2f,
            ),
            0.001f
        )
        assertEquals(
            29f,
            underlineRenderBottom(
                mode = UNDERLINE_MODE_WAVY,
                baseline = 16f,
                distancePx = 4f,
                strokeWidthPx = 6f,
                oneDpPx = 1f,
                waveAmplitudePx = 6f,
            ),
            0.001f
        )
    }

}
