package io.legado.app.ui.book.read.config

import io.legado.app.help.config.ReadBookConfig
import io.legado.app.utils.GSON
import io.legado.app.utils.fromJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TipTextSizeTest {

    @Test
    fun `legacy config keeps the previous twelve sp size`() {
        val config = GSON.fromJsonObject<ReadBookConfig.Config>("{}").getOrThrow()

        assertEquals(12, config.tipTextSize)
    }

    @Test
    fun `text size survives json and map export`() {
        val config = ReadBookConfig.Config(tipTextSize = 24)
        val restored = GSON.fromJsonObject<ReadBookConfig.Config>(
            GSON.toJson(config)
        ).getOrThrow()

        assertEquals(24, restored.tipTextSize)
        assertEquals(24, config.toMap()["tipTextSize"])
    }

    @Test
    fun `text size maps to seek bar progress`() {
        assertEquals(0, tipTextSizeToProgress(5))
        assertEquals(7, tipTextSizeToProgress(12))
        assertEquals(45, tipTextSizeToProgress(50))
        assertEquals(0, tipTextSizeToProgress(4))
        assertEquals(45, tipTextSizeToProgress(51))
    }

    @Test
    fun `seek bar progress maps to text size`() {
        assertEquals(5, tipTextSizeFromProgress(0))
        assertEquals(12, tipTextSizeFromProgress(7))
        assertEquals(50, tipTextSizeFromProgress(45))
        assertEquals(5, tipTextSizeFromProgress(-1))
        assertEquals(50, tipTextSizeFromProgress(46))
    }


}
