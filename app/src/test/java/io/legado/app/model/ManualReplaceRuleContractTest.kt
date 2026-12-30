package io.legado.app.model

import io.legado.app.data.entities.Book
import io.legado.app.utils.GSON
import io.legado.app.utils.fromJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualReplaceRuleContractTest {

    @Test
    fun `manual rule ids survive read config serialization`() {
        val config = Book.ReadConfig(manualReplaceRuleIds = listOf(9L, 4L))
        val restored = GSON.fromJsonObject<Book.ReadConfig>(GSON.toJson(config)).getOrThrow()
        val restoredLegacy = GSON.fromJsonObject<Book.ReadConfig>("{}").getOrThrow()

        assertEquals(listOf(9L, 4L), restored.manualReplaceRuleIds)
        assertTrue(Book.ReadConfig().manualReplaceRuleIds.isEmpty())
        assertTrue(restoredLegacy.manualReplaceRuleIds.isEmpty())
    }

    @Test
    fun `manual replace toggle defaults off and survives serialization`() {
        val enabled = Book.ReadConfig(
            manualReplaceRuleIds = listOf(9L, 4L),
            manualReplaceRuleEnabled = true
        )
        val restored = GSON.fromJsonObject<Book.ReadConfig>(GSON.toJson(enabled)).getOrThrow()
        val restoredLegacy = GSON.fromJsonObject<Book.ReadConfig>("{}").getOrThrow()

        assertTrue(restored.manualReplaceRuleEnabled)
        assertFalse(Book.ReadConfig().manualReplaceRuleEnabled)
        assertFalse(restoredLegacy.manualReplaceRuleEnabled)
    }

}
