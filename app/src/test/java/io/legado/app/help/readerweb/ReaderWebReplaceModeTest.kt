package io.legado.app.help.readerweb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderWebReplaceModeTest {

    @Test
    fun `explicit disable wins over active manual mode`() {
        val state = resolveBookReplaceMode(
            currentUseReplaceRule = true,
            currentManualReplaceRuleEnabled = true,
            currentSelectedRuleIds = listOf(1L, 2L),
            request = ReaderWebBookReplaceModeRequest(useReplaceRule = false),
        )
        assertFalse(state.useReplaceRule)
        assertTrue(state.manualReplaceRuleEnabled)
        assertEquals(listOf(1L, 2L), state.selectedRuleIds)
    }

    @Test
    fun `explicit disable wins even when enabling manual mode in same request`() {
        val state = resolveBookReplaceMode(
            currentUseReplaceRule = true,
            currentManualReplaceRuleEnabled = false,
            currentSelectedRuleIds = emptyList(),
            request = ReaderWebBookReplaceModeRequest(
                useReplaceRule = false,
                manualReplaceRuleEnabled = true,
                selectedRuleIds = listOf(3L),
            ),
        )
        assertFalse(state.useReplaceRule)
        assertTrue(state.manualReplaceRuleEnabled)
    }

    @Test
    fun `enabling manual mode without use flag turns use on`() {
        val state = resolveBookReplaceMode(
            currentUseReplaceRule = false,
            currentManualReplaceRuleEnabled = false,
            currentSelectedRuleIds = emptyList(),
            request = ReaderWebBookReplaceModeRequest(
                manualReplaceRuleEnabled = true,
                selectedRuleIds = listOf(1L, 1L, 2L),
            ),
        )
        assertTrue(state.useReplaceRule)
        assertTrue(state.manualReplaceRuleEnabled)
        assertEquals(listOf(1L, 2L), state.selectedRuleIds)
    }

    @Test
    fun `disabling manual mode keeps current use flag`() {
        val state = resolveBookReplaceMode(
            currentUseReplaceRule = false,
            currentManualReplaceRuleEnabled = true,
            currentSelectedRuleIds = listOf(1L),
            request = ReaderWebBookReplaceModeRequest(manualReplaceRuleEnabled = false),
        )
        assertFalse(state.useReplaceRule)
        assertFalse(state.manualReplaceRuleEnabled)
        assertEquals(listOf(1L), state.selectedRuleIds)
    }

    @Test
    fun `empty selection disables manual mode`() {
        val state = resolveBookReplaceMode(
            currentUseReplaceRule = true,
            currentManualReplaceRuleEnabled = true,
            currentSelectedRuleIds = listOf(1L),
            request = ReaderWebBookReplaceModeRequest(selectedRuleIds = emptyList()),
        )
        assertTrue(state.useReplaceRule)
        assertFalse(state.manualReplaceRuleEnabled)
        assertTrue(state.selectedRuleIds.isEmpty())
    }

    @Test
    fun `empty selection with manual flag does not force use on`() {
        val state = resolveBookReplaceMode(
            currentUseReplaceRule = false,
            currentManualReplaceRuleEnabled = false,
            currentSelectedRuleIds = emptyList(),
            request = ReaderWebBookReplaceModeRequest(manualReplaceRuleEnabled = true),
        )
        assertFalse(state.useReplaceRule)
        assertFalse(state.manualReplaceRuleEnabled)
    }

    @Test
    fun `omitted selection keeps current ids`() {
        val state = resolveBookReplaceMode(
            currentUseReplaceRule = true,
            currentManualReplaceRuleEnabled = true,
            currentSelectedRuleIds = listOf(5L, 6L),
            request = ReaderWebBookReplaceModeRequest(),
        )
        assertTrue(state.useReplaceRule)
        assertTrue(state.manualReplaceRuleEnabled)
        assertEquals(listOf(5L, 6L), state.selectedRuleIds)
    }
}
