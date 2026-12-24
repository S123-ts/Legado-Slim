package io.legado.app.help.readerweb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class ReaderWebServerTest {

    @Test
    fun `parse request target decodes query values`() {
        val bookUrl = "https://www.example.com/book/1?id=2&a=中文"
        val encoded = java.net.URLEncoder.encode(bookUrl, "UTF-8")
        val (path, query) = parseRequestTarget("/api/toc?bookUrl=$encoded&token=abc")
        assertEquals("/api/toc", path)
        assertEquals(bookUrl, query["bookUrl"])
        assertEquals("abc", query["token"])
    }

    @Test
    fun `parse request target keeps raw path and empty query`() {
        val (path, query) = parseRequestTarget("/index.html")
        assertEquals("/index.html", path)
        assertTrue(query.isEmpty())
    }

    @Test
    fun `root and index pages redirect to book keeping query`() {
        assertEquals("/book", readerWebPageRedirectTarget("/", ""))
        assertEquals("/book?token=abc", readerWebPageRedirectTarget("/", "token=abc"))
        assertEquals("/book?token=abc", readerWebPageRedirectTarget("/index.html", "token=abc"))
        assertEquals(null, readerWebPageRedirectTarget("/book", "token=abc"))
        assertEquals(null, readerWebPageRedirectTarget("/api/books", ""))
    }

    @Test
    fun `cookie value is extracted by name`() {
        assertEquals("v1", cookieValue("a=1; $READER_WEB_AUTH_COOKIE=v1; b=2", READER_WEB_AUTH_COOKIE))
        assertEquals("v2", cookieValue("$READER_WEB_AUTH_COOKIE=v2", READER_WEB_AUTH_COOKIE))
        assertEquals(null, cookieValue("a=1; b=2", READER_WEB_AUTH_COOKIE))
        assertEquals(null, cookieValue("$READER_WEB_AUTH_COOKIE=", READER_WEB_AUTH_COOKIE))
        assertEquals(null, cookieValue(null, READER_WEB_AUTH_COOKIE))
        assertEquals(null, cookieValue("", READER_WEB_AUTH_COOKIE))
    }

    @Test
    fun `session token verifies within ttl and rejects after expiry`() {
        val secret = "test-secret"
        val now = 1_700_000_000_000L
        val token = createSessionToken(secret, now)
        assertTrue(verifySessionToken(secret, token, now))
        assertTrue(verifySessionToken(secret, token, now + ReaderWebState.SESSION_TTL_MS - 1))
        assertFalse(verifySessionToken(secret, token, now + ReaderWebState.SESSION_TTL_MS))
        assertFalse(verifySessionToken("other-secret", token, now))
        assertFalse(verifySessionToken(secret, token + "x", now))
        assertFalse(verifySessionToken(secret, null, now))
        assertFalse(verifySessionToken(secret, "abc", now))
        assertFalse(verifySessionToken(secret, "", now))
    }

    @Test
    fun `password is four alphanumeric chars and refresh replaces it`() {
        val password = ReaderWebState.refreshPassword()
        assertEquals(4, password.length)
        assertTrue(password.all { it.isLetterOrDigit() })
        assertTrue(ReaderWebState.verifyPassword(password))
        assertTrue(ReaderWebState.verifyPassword(password.lowercase()))
        assertTrue(ReaderWebState.verifyPassword(password.uppercase()))
        assertFalse(ReaderWebState.verifyPassword(""))
        assertFalse(ReaderWebState.verifyPassword(null))
        assertFalse(ReaderWebState.verifyPassword("!!!!"))
        val next = ReaderWebState.refreshPassword()
        assertTrue(ReaderWebState.verifyPassword(next))
        if (!next.equals(password, ignoreCase = true)) {
            assertFalse(ReaderWebState.verifyPassword(password))
        }
    }

    @Test
    fun `five consecutive failures ban ip`() {
        val ip = "203.0.113.77"
        ReaderWebState.clearAuthFailures(ip)
        repeat(4) { assertEquals(0L, ReaderWebState.recordAuthFailure(ip)) }
        assertTrue(ReaderWebState.recordAuthFailure(ip) > 0)
        assertTrue(ReaderWebState.ipBanRemainingMs(ip) > 0)
        ReaderWebState.clearAuthFailures(ip)
        assertEquals(0L, ReaderWebState.ipBanRemainingMs(ip))
    }

    @Test
    fun `banned ip count and clear all`() {
        val now = 1_700_000_000_000L
        val bannedIp = "203.0.113.88"
        val normalIp = "203.0.113.89"
        ReaderWebState.clearAllAuthFailures()
        repeat(5) { ReaderWebState.recordAuthFailure(bannedIp, now) }
        ReaderWebState.recordAuthFailure(normalIp, now)
        assertEquals(1, ReaderWebState.bannedIpCount(now))
        assertEquals(1, ReaderWebState.bannedIpCount(now + ReaderWebState.IP_BAN_MS - 1))
        assertEquals(0, ReaderWebState.bannedIpCount(now + ReaderWebState.IP_BAN_MS))
        repeat(5) { ReaderWebState.recordAuthFailure(bannedIp, now) }
        assertEquals(1, ReaderWebState.bannedIpCount(now))
        ReaderWebState.clearAllAuthFailures()
        assertEquals(0, ReaderWebState.bannedIpCount(now))
    }

    @Test
    fun `private lan addresses are allowed`() {
        assertTrue(isPrivateLanAddress(InetAddress.getByName("192.168.1.10")))
        assertTrue(isPrivateLanAddress(InetAddress.getByName("10.0.0.5")))
        assertTrue(isPrivateLanAddress(InetAddress.getByName("172.16.0.1")))
        assertTrue(isPrivateLanAddress(InetAddress.getByName("172.31.255.254")))
        assertTrue(isPrivateLanAddress(InetAddress.getByName("127.0.0.1")))
        assertTrue(isPrivateLanAddress(InetAddress.getByName("::1")))
        assertTrue(isPrivateLanAddress(InetAddress.getByName("fc00::1")))
        assertTrue(isPrivateLanAddress(InetAddress.getByName("fd12:3456::1")))
    }

    @Test
    fun `public and out of range addresses are rejected`() {
        assertFalse(isPrivateLanAddress(null))
        assertFalse(isPrivateLanAddress(InetAddress.getByName("8.8.8.8")))
        assertFalse(isPrivateLanAddress(InetAddress.getByName("172.32.0.1")))
        assertFalse(isPrivateLanAddress(InetAddress.getByName("192.169.0.1")))
        assertFalse(isPrivateLanAddress(InetAddress.getByName("2001:db8::1")))
    }

    @Test
    fun `progress ahead compares chapter first then position`() {
        // 章节更大即更靠前，与章内位置无关
        assertTrue(isProgressAhead(5, 0, 4, 99999))
        assertFalse(isProgressAhead(4, 99999, 5, 0))
        // 同章内位置更大即更靠前
        assertTrue(isProgressAhead(5, 300, 5, 100))
        assertFalse(isProgressAhead(5, 100, 5, 300))
        // 相等不算更靠前，避免回写抖动
        assertFalse(isProgressAhead(5, 300, 5, 300))
        assertFalse(isProgressAhead(0, 0, 0, 0))
    }

    @Test
    fun `aloud state tracks cursor playing pause and clear`() {
        val now = System.currentTimeMillis()
        ReaderWebState.clearAloud()
        assertEquals(null, ReaderWebState.currentAloud(now))

        ReaderWebState.updateAloud("book-a", 3, 120)
        val playing = ReaderWebState.currentAloud(now)
        assertEquals("book-a", playing?.bookUrl)
        assertEquals(3, playing?.chapterIndex)
        assertEquals(120, playing?.chapterStart)
        assertEquals(true, playing?.playing)

        ReaderWebState.updateAloud("book-a", 3, 240)
        assertEquals(240, ReaderWebState.currentAloud(now)?.chapterStart)

        ReaderWebState.setAloudPlaying(false)
        val paused = ReaderWebState.currentAloud(now)
        assertEquals(false, paused?.playing)
        assertEquals(240, paused?.chapterStart)
        // 暂停态保留高亮，不因时间流逝过期
        assertEquals(240, ReaderWebState.currentAloud(now + 60_000L)?.chapterStart)

        ReaderWebState.clearAloud()
        assertEquals(null, ReaderWebState.currentAloud(now))
    }

    @Test
    fun `aloud playing state expires when stale`() {
        val now = System.currentTimeMillis()
        ReaderWebState.clearAloud()
        ReaderWebState.updateAloud("book-b", 1, 50)
        assertEquals(50, ReaderWebState.currentAloud(now)?.chapterStart)
        assertEquals(null, ReaderWebState.currentAloud(now + 20_000L))
        ReaderWebState.clearAloud()
    }

    @Test
    fun `phone and web marks stay independent`() {
        val phone = ReaderWebMark(3, 120, "第三章", 1000L)
        val web = ReaderWebMark(8, 400, "第八章", 2000L)
        val empty = ReaderWebMarks()
        assertEquals(phone, empty.withPhone(phone).phone)
        assertEquals(null, empty.withPhone(phone).web)
        assertEquals(web, empty.withWeb(web).web)
        assertEquals(null, empty.withWeb(web).phone)
        // 更新一端不影响另一端
        val both = empty.withPhone(phone).withWeb(web)
        val newerPhone = ReaderWebMark(5, 0, "第五章", 3000L)
        assertEquals(newerPhone, both.withPhone(newerPhone).phone)
        assertEquals(web, both.withPhone(newerPhone).web)
        assertEquals(phone, both.withWeb(ReaderWebMark(9, 0)).phone)
    }
}
