package io.legado.app.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadAloudSentenceStartTest {

    @Test
    fun `only visible-position reading rewinds to a sentence`() {
        assertTrue(shouldRewindReadAloudToSentenceStart(true, false))
        assertFalse(shouldRewindReadAloudToSentenceStart(false, false))
        assertFalse(shouldRewindReadAloudToSentenceStart(true, true))
    }

    @Test
    fun `sentence search uses the nearest terminator and falls back to paragraph start`() {
        val text = "第一句。第二句还很长！第三句"

        assertEquals(text.indexOf("第二句"), findReadAloudSentenceStart(text, text.indexOf("很长")))
        assertEquals(text.indexOf("第三句"), findReadAloudSentenceStart(text, text.indexOf("三句") + 1))
        assertEquals(0, findReadAloudSentenceStart(text, text.indexOf('。')))
        assertEquals(0, findReadAloudSentenceStart("整段没有句末标点", Int.MAX_VALUE))
    }

    @Test
    fun `sentence search keeps opening quotes and ignores decimal dots`() {
        val quoted = "第一句。”  “第二句仍在继续"
        val decimal = "版本 3.14 仍在同一句。下一句"
        val shortSentences = "Hello. Go. Next sentence."

        assertEquals(
            quoted.indexOf('“'),
            findReadAloudSentenceStart(quoted, quoted.indexOf("仍在"))
        )
        assertEquals(0, findReadAloudSentenceStart(decimal, decimal.indexOf("仍在")))
        assertEquals(
            decimal.indexOf("下一句"),
            findReadAloudSentenceStart(decimal, decimal.length)
        )
        assertEquals(
            shortSentences.indexOf("Next"),
            findReadAloudSentenceStart(shortSentences, shortSentences.length)
        )
    }
}
