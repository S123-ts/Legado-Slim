package io.legado.app.model

import io.legado.app.data.entities.Book
import io.legado.app.utils.GSON
import io.legado.app.utils.fromJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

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

    private fun source(relativePath: String): String {
        val userDir = requireNotNull(System.getProperty("user.dir"))
        val root = generateSequence(File(userDir)) { it.parentFile }
            .first { File(it, "app/src/main").isDirectory }
        return File(root, relativePath).readText().replace("\r\n", "\n")
    }
}
