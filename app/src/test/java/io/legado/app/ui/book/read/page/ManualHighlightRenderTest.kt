package io.legado.app.ui.book.read.page

import io.legado.app.help.HighlightRuleMatcher.RuleMatch
import io.legado.app.help.HighlightStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ManualHighlightRenderTest {

    @Test
    fun `line start boundary does not read or include the previous column`() {
        var invoked = false

        val length = highlightSelectionEndLength(-1) {
            invoked = true
            4
        }

        assertEquals(0, length)
        assertFalse(invoked)
    }

    @Test
    fun `paragraph breaks alone cannot create an invisible highlight`() {
        assertFalse("".hasHighlightableText())
        assertFalse("\r\n".hasHighlightableText())
        assertTrue(" ".hasHighlightableText())
        assertTrue("text\n".hasHighlightableText())
    }

    @Test
    fun `click ranges use full half-open column intervals`() {
        assertTrue(highlightRangeIntersects(0, 2, 1, 2))
        assertFalse(highlightRangeIntersects(0, 1, 1, 2))
        assertFalse(highlightRangeIntersects(1, 1, 0, 2))
    }

    @Test
    fun `automatic click match respects title gate and last rule priority`() {
        val style = HighlightStyle(fill = 1)
        val matches = listOf(
            RuleMatch(1, 2, 1, style, applyToTitle = false, applyToBody = true),
            RuleMatch(1, 2, 2, style, applyToTitle = true, applyToBody = false)
        )

        assertEquals(1L, highlightRuleAtColumn(matches, 0, 2, isTitle = false)?.ruleId)
        assertEquals(2L, highlightRuleAtColumn(matches, 0, 2, isTitle = true)?.ruleId)
        assertNull(highlightRuleAtColumn(matches.take(1), 0, 2, isTitle = true))
        assertNull(highlightRuleAtColumn(matches.drop(1), 0, 2, isTitle = false))
        assertNull(highlightRuleAtColumn(matches, 2, 3, isTitle = false))
    }

    @Test
    fun `custom font advance scaling keeps layout width`() {
        assertEquals(0.5f, HighlightDraw.textAdvanceScale(10f, 20f), 0f)
        assertEquals(1f, HighlightDraw.textAdvanceScale(0f, 20f), 0f)
        assertEquals(1f, HighlightDraw.textAdvanceScale(10f, 0f), 0f)
        assertEquals(1f, HighlightDraw.textAdvanceScale(Float.NaN, 20f), 0f)
    }

    private fun readProjectFile(pathInApp: String): String {
        return sequenceOf(File(pathInApp), File("app/$pathInApp"))
            .first(File::isFile)
            .readText()
    }
}
