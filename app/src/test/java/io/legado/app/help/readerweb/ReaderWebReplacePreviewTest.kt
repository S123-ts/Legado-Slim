package io.legado.app.help.readerweb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderWebReplacePreviewTest {

    @Test
    fun `java inline flags are accepted by preview`() {
        val response = ReaderWebRepository.replaceRulePreview(
            ReaderWebReplacePreviewRequest(
                pattern = "(?m)^[ \\t]+$\\n?",
                replacement = "",
                isRegex = true,
                sample = "第一行\n  \n第二行\n",
            )
        )
        assertTrue(response.matched)
        assertEquals("第一行\n第二行\n", response.after)
    }

    @Test
    fun `literal preview replaces without regex`() {
        val response = ReaderWebRepository.replaceRulePreview(
            ReaderWebReplacePreviewRequest(
                pattern = "a.b",
                replacement = "",
                isRegex = false,
                sample = "xa.b aXb",
            )
        )
        assertTrue(response.matched)
        assertEquals("x aXb", response.after)
    }

    @Test
    fun `invalid regex is rejected with 400`() {
        val error = runCatching {
            ReaderWebRepository.replaceRulePreview(
                ReaderWebReplacePreviewRequest(
                    pattern = "(?m)^[",
                    replacement = "",
                    isRegex = true,
                    sample = "abc",
                )
            )
        }.exceptionOrNull()
        assertTrue(error is ReaderWebException)
        assertEquals(400, (error as ReaderWebException).status)
    }

    @Test
    fun `invalid replacement group is rejected with 400`() {
        val error = runCatching {
            ReaderWebRepository.replaceRulePreview(
                ReaderWebReplacePreviewRequest(
                    pattern = "a",
                    replacement = "\$9",
                    isRegex = true,
                    sample = "abc",
                )
            )
        }.exceptionOrNull()
        assertTrue(error is ReaderWebException)
        assertEquals(400, (error as ReaderWebException).status)
    }

    @Test
    fun `js replacement is rejected`() {
        val error = runCatching {
            ReaderWebRepository.replaceRulePreview(
                ReaderWebReplacePreviewRequest(
                    pattern = "a",
                    replacement = "@js:result",
                    isRegex = true,
                    sample = "abc",
                )
            )
        }.exceptionOrNull()
        assertTrue(error is ReaderWebException)
        assertEquals(400, (error as ReaderWebException).status)
    }
}
