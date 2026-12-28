package io.legado.app.ui.book.read.config

import io.legado.app.help.config.ReadBookConfig
import io.legado.app.utils.GSON
import io.legado.app.utils.fromJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TitleFontTest {

    @Test
    fun `legacy config inherits the text font`() {
        val config = GSON.fromJsonObject<ReadBookConfig.Config>(
            """{"textFont":"body.ttf"}"""
        ).getOrThrow()

        assertEquals("", config.titleFont)
        assertEquals("", config.toMap()["titleFont"])
    }

    @Test
    fun `title font survives json round trip`() {
        val config = ReadBookConfig.Config(
            textFont = "body.ttf",
            titleFont = "title.ttf",
        )
        val restored = GSON.fromJsonObject<ReadBookConfig.Config>(
            GSON.toJson(config)
        ).getOrThrow()

        assertEquals("title.ttf", restored.titleFont)
        assertEquals("title.ttf", restored.toMap()["titleFont"])
    }


}
