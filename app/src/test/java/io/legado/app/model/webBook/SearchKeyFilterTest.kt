package io.legado.app.model.webBook

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchKeyFilterTest {

    @Test
    fun `keeps contiguous substring and rejects interleaved chars`() {
        assertTrue(matchesSearchKey("123", "", null, "123"))
        assertTrue(matchesSearchKey("1234", "", null, "123"))
        assertFalse(matchesSearchKey("1324", "", null, "123"))
        assertFalse(matchesSearchKey("12 3", "", null, "123"))
    }

    @Test
    fun `matches name author or kind ignoring case`() {
        assertTrue(matchesSearchKey("ABC", "", null, "abc"))
        assertTrue(matchesSearchKey("Other", "Abc Author", null, "abc"))
        assertTrue(matchesSearchKey("Other", "", "都市,abc", "ABC"))
        assertFalse(matchesSearchKey("Other", "Writer", "都市", "abc"))
    }

    @Test
    fun `all space separated tokens must match`() {
        assertTrue(matchesSearchKey("1234", "", null, "123 4"))
        assertTrue(matchesSearchKey("123", "456", null, "123 456"))
        assertFalse(matchesSearchKey("123", "", null, "123 456"))
    }
}
