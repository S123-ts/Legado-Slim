package io.legado.app.help

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DefaultRssSourcesRemovalTest {

    @Test
    fun `built-in rss sources are empty and upgrade cleanup is enabled`() {
        val json = source("app/src/main/assets/defaultData/rssSources.json")
        assertEquals("[]", json.trim())
        assertFalse(json.contains("yuque.com", ignoreCase = true))
        assertFalse(json.contains("lanzout.com", ignoreCase = true))
        assertFalse(json.contains("jsdelivr", ignoreCase = true))

        val config = source("app/src/main/java/io/legado/app/help/config/LocalConfig.kt")
        assertTrue(config.contains("!isLastVersion(8, \"rssSourceVersion\")"))
        assertFalse(config.contains("isLastVersion(7, \"rssSourceVersion\")"))

        val defaultData = source("app/src/main/java/io/legado/app/help/DefaultData.kt")
        assertTrue(defaultData.contains("removedDefaultRssSourceUrls"))
        assertTrue(defaultData.contains("https://www.yuque.com/legado"))
        assertTrue(defaultData.contains("https://www.lanzout.com/b0bw8jwoh"))
        assertFalse(defaultData.contains("rssSourceDao.deleteDefault()"))
    }

    private fun source(path: String): String {
        return listOf(File(path), File("../$path"))
            .first { it.isFile }
            .readText()
            .replace("\r\n", "\n")
    }
}
