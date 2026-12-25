package io.legado.app.ui.book.read.page.provider

import io.legado.app.model.isContentLoadFailurePlaceholder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class NativeReviewProviderSourceTest {

    @Test
    fun `failed body content cannot enable review rendering`() {
        val provider = projectFile(
            "src/main/java/io/legado/app/ui/book/read/page/provider/ChapterProvider.kt"
        ).readText().normalizeLines()
        val readBook = projectFile(
            "src/main/java/io/legado/app/model/ReadBook.kt"
        ).readText().normalizeLines()
        val providerBlock = provider.substringAfter("fun getTextChapterAsync(")
            .substringBefore("fun upStyle()")

        assertTrue("获取正文失败\ntimeout".isContentLoadFailurePlaceholder())
        assertTrue("加载正文失败\n没有书源".isContentLoadFailurePlaceholder())
        assertFalse("获取正文失败是章节正文".isContentLoadFailurePlaceholder())
        assertTrue(
            providerBlock.contains(
                "hasBodyContent: Boolean = bookContent.textList.isNotEmpty()"
            )
        )
        assertTrue(providerBlock.contains("hasBodyContent = hasBodyContent"))
        assertEquals(
            2,
            Regex(
                """hasBodyContent\s*=\s*contents\.textList\.isNotEmpty\(\)\s*&&\s*""" +
                    """!content\.isContentLoadFailurePlaceholder\(\)"""
            ).findAll(readBook).count()
        )
    }

    private fun String.normalizeLines(): String = replace("\r\n", "\n")

    private fun projectFile(pathInApp: String): File {
        return listOf(File(pathInApp), File("app/$pathInApp"))
            .firstOrNull { it.isFile }
            ?: error("Missing project file: $pathInApp")
    }
}
