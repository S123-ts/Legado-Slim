package io.legado.app.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadAloudSpeechUnitsTest {

    @Test fun preferenceFallsBackToAuto() {
        assertEquals(SystemSpeechPunctuation.AUTO, SystemSpeechPunctuation.fromPreference(null))
        assertEquals(SystemSpeechPunctuation.AUTO, SystemSpeechPunctuation.fromPreference("unknown"))
        assertEquals(SystemSpeechPunctuation.SENTENCE, SystemSpeechPunctuation.fromPreference("sentence"))
        assertEquals(SystemSpeechPunctuation.COMMA, SystemSpeechPunctuation.fromPreference("comma"))
        assertEquals(SystemSpeechPunctuation.PARAGRAPH, SystemSpeechPunctuation.fromPreference("paragraph"))
    }

    @Test fun autoKeepsExistingBoundary() {
        val text = "第一句。第二句，还没完！第三句。"
        assertEquals(
            speechChunkEnd(text, 0, 4000),
            systemSpeechChunkEnd(text, 0, 4000, SystemSpeechPunctuation.AUTO)
        )
    }

    @Test fun sentenceAndCommaUseDifferentBoundaries() {
        val text = "第一句，中间停顿。第二句，继续说！"
        assertEquals(9, systemSpeechChunkEnd(text, 0, 4000, SystemSpeechPunctuation.SENTENCE))
        assertEquals(4, systemSpeechChunkEnd(text, 0, 4000, SystemSpeechPunctuation.COMMA))
        assertEquals(9, systemSpeechChunkEnd(text, 4, 4000, SystemSpeechPunctuation.COMMA))
    }

    @Test fun paragraphKeepsWholeParagraphAndDoesNotSplitSurrogatePair() {
        val text = "完整自然段，不按页面切开。"
        assertEquals(text.length, systemSpeechChunkEnd(text, 0, 4000, SystemSpeechPunctuation.PARAGRAPH))
        val emoji = "甲".repeat(9) + "😀" + "乙".repeat(5)
        val end = systemSpeechChunkEnd(emoji, 0, 10, SystemSpeechPunctuation.PARAGRAPH)
        assertEquals(9, end)
        assertFalse(Character.isHighSurrogate(emoji[end - 1]))
    }

    @Test fun numbersAndEnglishAbbreviationsStayTogether() {
        val decimal = "价格是 3.14 元，还有 1,000 件。"
        assertEquals(11, systemSpeechChunkEnd(decimal, 0, 4000, SystemSpeechPunctuation.COMMA))
        assertEquals(decimal.length, systemSpeechChunkEnd(decimal, 11, 4000, SystemSpeechPunctuation.COMMA))
        val abbr = "Mr. Smith arrived. 然后他离开了。"
        assertEquals(18, systemSpeechChunkEnd(abbr, 0, 4000, SystemSpeechPunctuation.SENTENCE))
    }

    @Test fun chunksCoverParagraphWithoutLoss() {
        val text = "第一段，带逗号。第二段！第三段？末尾。"
        for (punctuation in listOf(SystemSpeechPunctuation.SENTENCE, SystemSpeechPunctuation.COMMA)) {
            var start = 0
            val chunks = buildList {
                while (start < text.length) {
                    val end = systemSpeechChunkEnd(text, start, 4000, punctuation)
                    assertTrue(end > start)
                    add(text.substring(start, end))
                    start = end
                }
            }
            assertEquals(text, chunks.joinToString(""))
        }
    }
}
