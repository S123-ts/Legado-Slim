package io.legado.app.rank

import io.legado.app.model.rank.source.fanqie.AuthorMetaParser
import io.legado.app.model.rank.MetaParseResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthorMetaParserTest {

    @Test
    fun `parse ok reads profile_gender and valid score`() {
        val body = """
            {
              "isSuccess": true,
              "gender": 0,
              "data": {
                "code": "0",
                "data": {
                  "book_id": "1001",
                  "gender": 0,
                  "score": 8.5,
                  "author_info": {"gender": 2, "profile_gender": 1}
                }
              }
            }
        """.trimIndent()
        val result = AuthorMetaParser.parse(body)
        assertTrue(result is MetaParseResult.Ok)
        result as MetaParseResult.Ok
        assertEquals(1, result.gender)
        assertEquals(8.5, result.rating!!, 0.0001)
    }

    @Test
    fun `parse treats profile_gender 2 or missing as unknown`() {
        val value = """{"data":{"code":"0","data":{"book_id":"1","author_info":{"profile_gender":2},"score":0}}}"""
        val r1 = AuthorMetaParser.parse(value) as MetaParseResult.Ok
        assertEquals(null, r1.gender)
        assertEquals(null, r1.rating)

        val missing = """{"data":{"code":"0","data":{"book_id":"1","score":10}}}"""
        val r2 = AuthorMetaParser.parse(missing) as MetaParseResult.Ok
        assertEquals(null, r2.gender)
        assertEquals(10.0, r2.rating!!, 0.0001)
    }

    @Test
    fun `parse rejects score outside 0 to 10`() {
        val high = """{"data":{"code":"0","data":{"book_id":"1","score":11.5}}}"""
        val low = """{"data":{"code":"0","data":{"book_id":"1","score":-1}}}"""
        val stringScore = """{"data":{"code":"0","data":{"book_id":"1","score":"8.8"}}}"""
        assertEquals(null, (AuthorMetaParser.parse(high) as MetaParseResult.Ok).rating)
        assertEquals(null, (AuthorMetaParser.parse(low) as MetaParseResult.Ok).rating)
        assertEquals(8.8, (AuthorMetaParser.parse(stringScore) as MetaParseResult.Ok).rating!!, 0.0001)
    }

    @Test
    fun `parse reports BOOK_REMOVE as removed`() {
        val body = """{"data":{"code":500,"message":"BOOK_REMOVE"}}"""
        assertEquals(MetaParseResult.BookRemoved, AuthorMetaParser.parse(body))
    }

    @Test
    fun `parse reports line failures`() {
        assertTrue(AuthorMetaParser.parse("not json") is MetaParseResult.LineFailure)
        assertTrue(AuthorMetaParser.parse("""{"data":"java.lang.Throwable: stack"}""") is MetaParseResult.LineFailure)
        assertTrue(AuthorMetaParser.parse("""{"data":{"code":500,"message":"ERROR"}}""") is MetaParseResult.LineFailure)
        assertTrue(AuthorMetaParser.parse("""{"data":null}""") is MetaParseResult.LineFailure)
        assertTrue(AuthorMetaParser.parse("""{"data":{"code":"0","data":{}}}""") is MetaParseResult.LineFailure)
        assertTrue(AuthorMetaParser.parse("""{"data":{"code":"0"}}""") is MetaParseResult.LineFailure)
    }
}
