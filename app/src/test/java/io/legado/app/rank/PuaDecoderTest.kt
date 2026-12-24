package io.legado.app.rank

import io.legado.app.model.rank.source.fanqie.PuaDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PuaDecoderTest {

    // 表0 从 U+E3E8 起，表1 从 U+E3E9 起；表0 越界时才查表1
    private val tables = listOf(
        listOf("A", "B"),
        listOf("D", "E")
    )

    @Test
    fun `decodeWithTables maps first table then falls back to second`() {
        // U+E3E8 -> 表0[0] = "A"；U+E3E9 -> 表0[1] = "B"
        assertEquals("AB", PuaDecoder.decodeWithTables("\uE3E8\uE3E9", tables))
        // U+E3EA -> 表0 offset 2 越界，回退表1 offset 1 = "E"
        assertEquals("E", PuaDecoder.decodeWithTables("\uE3EA", tables))
        // U+E3EB -> 两张表都越界 → 原样保留
        assertEquals("\uE3EB", PuaDecoder.decodeWithTables("\uE3EB", tables))
    }

    @Test
    fun `decodeWithTables keeps normal chars and empty table`() {
        assertEquals("正常文字", PuaDecoder.decodeWithTables("正常文字", tables))
        assertEquals("\uE3E8", PuaDecoder.decodeWithTables("\uE3E8", emptyList()))
        assertEquals("\uE3E8", PuaDecoder.decodeWithTables("\uE3E8", listOf(listOf("?"))))
    }

    @Test
    fun `containsPua detects private use area only`() {
        assertTrue(PuaDecoder.containsPua("\uE3E8"))
        assertTrue(PuaDecoder.containsPua("abc\uF8FF"))
        assertFalse(PuaDecoder.containsPua("正常文字 abc"))
        assertFalse(PuaDecoder.containsPua(null))
    }
}
