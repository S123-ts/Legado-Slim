package io.legado.app.help.readerweb

import io.legado.app.utils.GSON
import io.legado.app.utils.fromJsonObject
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
    fun `root and index pages redirect to book`() {
        assertEquals("/book", readerWebPageRedirectTarget("/"))
        assertEquals("/book", readerWebPageRedirectTarget("/index.html"))
        assertEquals(null, readerWebPageRedirectTarget("/book"))
        assertEquals(null, readerWebPageRedirectTarget("/api/books"))
    }

    @Test
    fun `shared css path matches root and book relative forms only`() {
        assertTrue(isReaderWebSharedCssPath("/reader-shared.css"))
        assertTrue(isReaderWebSharedCssPath("/book/reader-shared.css"))
        assertFalse(isReaderWebSharedCssPath("/book"))
        assertFalse(isReaderWebSharedCssPath("/book/"))
        assertFalse(isReaderWebSharedCssPath("/reader-shared.css/extra"))
        assertFalse(isReaderWebSharedCssPath("/api/books"))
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
        // 播放中心跳续期：长段落无进度回调时不应过期
        ReaderWebState.updateAloud("book-b", 1, 50)
        ReaderWebState.touchAloud(now + 9_000L)
        assertEquals(50, ReaderWebState.currentAloud(now + 15_000L)?.chapterStart)
        assertEquals(null, ReaderWebState.currentAloud(now + 20_000L))
        // 心跳按书校验：手机在别的书朗读时不续期旧游标
        ReaderWebState.updateAloud("book-b", 1, 50)
        ReaderWebState.touchAloud(now + 9_000L, bookUrl = "book-other")
        assertEquals(null, ReaderWebState.currentAloud(now + 20_000L))
        ReaderWebState.clearAloud()
    }

    @Test
    fun `idle timeout triggers one hour after last access`() {
        val now = System.currentTimeMillis()
        ReaderWebState.resetAccess(now)
        assertFalse(ReaderWebState.isIdleTimeout(now))
        assertFalse(ReaderWebState.isIdleTimeout(now + ReaderWebState.IDLE_TIMEOUT_MS - 1))
        assertTrue(ReaderWebState.isIdleTimeout(now + ReaderWebState.IDLE_TIMEOUT_MS))
        // 访问刷新计时
        ReaderWebState.touchAccess(now + 30_000L)
        assertFalse(ReaderWebState.isIdleTimeout(now + ReaderWebState.IDLE_TIMEOUT_MS))
        assertTrue(
            ReaderWebState.isIdleTimeout(now + 30_000L + ReaderWebState.IDLE_TIMEOUT_MS)
        )
        // 重新启动服务重置计时
        ReaderWebState.markStarting()
        assertFalse(ReaderWebState.isIdleTimeout())
        ReaderWebState.markStopped()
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

    @Test
    fun `history keeps latest per chapter and moves revisited chapter to front`() {
        val first = ReaderWebMark(1, 0, "第一章", 1000L)
        val second = ReaderWebMark(2, 50, "第二章", 2000L)
        val third = ReaderWebMark(3, 10, "第三章", 3000L)
        val marks = ReaderWebMarks().withHistory(first).withHistory(second).withHistory(third)
        assertEquals(listOf(3, 2, 1), marks.history.map { it.durChapterIndex })
        // 同一章再次保存只更新置顶条目，不重复追加
        val updated = marks.withHistory(ReaderWebMark(2, 80, "第二章", 4000L))
        assertEquals(listOf(2, 3, 1), updated.history.map { it.durChapterIndex })
        assertEquals(80, updated.history.first().durChapterPos)
        assertEquals(4000L, updated.history.first().durChapterTime)
        assertEquals(3, updated.history.size)
        // 回到旧章：移到最前
        val back = updated.withHistory(ReaderWebMark(1, 0, "第一章", 5000L))
        assertEquals(listOf(1, 2, 3), back.history.map { it.durChapterIndex })
    }

    @Test
    fun `history is capped at max entries`() {
        var marks = ReaderWebMarks()
        for (i in 0 until READER_WEB_HISTORY_MAX + 5) {
            marks = marks.withHistory(ReaderWebMark(i, i * 10, "第${i + 1}章", i.toLong()))
        }
        assertEquals(READER_WEB_HISTORY_MAX, marks.history.size)
        assertEquals(READER_WEB_HISTORY_MAX + 4, marks.history.first().durChapterIndex)
        assertEquals(5, marks.history.last().durChapterIndex)
    }

    @Test
    fun `old marks json without history parses to empty history`() {
        val json = """{"book":{"phone":{"durChapterIndex":1,"durChapterPos":20,"durChapterTitle":"第一章","durChapterTime":10}}}"""
        val parsed = GSON.fromJsonObject<Map<String, ReaderWebMarks>>(json).getOrThrow()
        assertEquals(emptyList<ReaderWebMark>(), parsed.getValue("book").history)
        assertEquals(1, parsed.getValue("book").phone?.durChapterIndex)
        // 缺 history 的旧数据继续追加不会抛异常
        val appended = parsed.getValue("book").withHistory(ReaderWebMark(2, 0, "第二章", 20L))
        assertEquals(listOf(2), appended.history.map { it.durChapterIndex })
    }

    @Test
    fun `history inserts by time when saves arrive out of order`() {
        val newer = ReaderWebMark(3, 0, "第三章", 3000L)
        val older = ReaderWebMark(2, 0, "第二章", 2000L)
        val marks = ReaderWebMarks().withHistory(newer).withHistory(older)
        assertEquals(listOf(3, 2), marks.history.map { it.durChapterIndex })
        // 迟到的旧保存不会顶到最前，也不会挤掉更新的条目
        val middle = ReaderWebMark(1, 0, "第一章", 2500L)
        val sorted = marks.withHistory(middle)
        assertEquals(listOf(3, 1, 2), sorted.history.map { it.durChapterIndex })
        // 同章旧时间保存替换原条目并按时间重排
        val stale = sorted.withHistory(ReaderWebMark(3, 10, "第三章", 1000L))
        assertEquals(listOf(1, 2, 3), stale.history.map { it.durChapterIndex })
    }

    @Test
    fun `old marks backfill history from phone and web`() {
        val phone = ReaderWebMark(2, 20, "第二章", 2000L)
        val web = ReaderWebMark(1, 10, "第一章", 1000L)
        val marks = ReaderWebMarks(phone = phone, web = web).withBackfilledHistory()
        assertEquals(listOf(2, 1), marks.history.map { it.durChapterIndex })
        // 同一章只留较新的一条
        val same = ReaderWebMarks(
            phone = ReaderWebMark(5, 80, "第五章", 5000L),
            web = ReaderWebMark(5, 20, "第五章", 3000L),
        ).withBackfilledHistory()
        assertEquals(1, same.history.size)
        assertEquals(80, same.history.first().durChapterPos)
        // 已有历史时不回填覆盖
        val existing = ReaderWebMarks(phone = phone, history = listOf(web))
        assertEquals(listOf(1), existing.withBackfilledHistory().history.map { it.durChapterIndex })
        assertEquals(emptyList<ReaderWebMark>(), ReaderWebMarks().withBackfilledHistory().history)
    }

    @Test
    fun `history keeps only most recent books`() {
        val all = (0 until READER_WEB_HISTORY_BOOK_MAX + 3).associate { i ->
            val mark = ReaderWebMark(i, 0, "第${i + 1}章", i.toLong() * 1000)
            "book-$i" to ReaderWebMarks(phone = mark).withHistory(mark)
        }
        val pruned = pruneMarksHistory(all)
        assertEquals(READER_WEB_HISTORY_BOOK_MAX, pruned.values.count { it.history.isNotEmpty() })
        assertTrue(pruned.getValue("book-${READER_WEB_HISTORY_BOOK_MAX + 2}").history.isNotEmpty())
        assertEquals(emptyList<ReaderWebMark>(), pruned.getValue("book-0").history)
        // 被裁掉历史的书仍保留手机/电脑位置
        assertEquals(0, pruned.getValue("book-0").phone?.durChapterIndex)
        // 当前写入的书始终保留历史
        val keepCurrent = pruneMarksHistory(all, keepUrl = "book-0")
        assertTrue(keepCurrent.getValue("book-0").history.isNotEmpty())
        assertEquals(READER_WEB_HISTORY_BOOK_MAX + 1, keepCurrent.values.count { it.history.isNotEmpty() })
    }

    @Test
    fun `aloud control action normalizes aliases and rejects unknown`() {
        assertEquals("pause", normalizeAloudControlAction("pause"))
        assertEquals("resume", normalizeAloudControlAction(" Resume "))
        assertEquals("toggle", normalizeAloudControlAction("TOGGLE"))
        assertEquals("prev", normalizeAloudControlAction("prev"))
        assertEquals("next", normalizeAloudControlAction("next"))
        assertEquals("prevChapter", normalizeAloudControlAction("prevchapter"))
        assertEquals("nextChapter", normalizeAloudControlAction("NextChapter"))
        assertEquals("stop", normalizeAloudControlAction(" stop "))
        assertEquals("fromHere", normalizeAloudControlAction(" FromHere "))
        assertEquals("start", normalizeAloudControlAction("Start"))
        assertEquals(null, normalizeAloudControlAction(null))
        assertEquals(null, normalizeAloudControlAction(""))
        assertEquals(null, normalizeAloudControlAction("play"))
        assertEquals(null, normalizeAloudControlAction("prevParagraph"))
    }

    @Test
    fun `header token accepts bearer and x reader token`() {
        assertEquals("abc", headerToken(mapOf("authorization" to "Bearer abc")))
        assertEquals("abc", headerToken(mapOf("authorization" to "bearer  abc ")))
        assertEquals("xyz", headerToken(mapOf("x-reader-token" to " xyz ")))
        assertEquals("xyz", headerToken(mapOf("authorization" to "Basic zzz", "x-reader-token" to "xyz")))
        assertEquals(null, headerToken(emptyMap()))
        assertEquals(null, headerToken(mapOf("authorization" to "Basic abc")))
        assertEquals(null, headerToken(mapOf("x-reader-token" to "  ")))
    }

    @Test
    fun `web hex color normalizes 6 and 8 digit values`() {
        assertEquals("#EEEEEE", normalizeWebHexColor("#EEEEEE"))
        assertEquals("#F5F1E8", normalizeWebHexColor(" #FFF5F1E8 "))
        assertEquals(null, normalizeWebHexColor("#FFF"))
        assertEquals(null, normalizeWebHexColor("F5F1E8"))
        assertEquals(null, normalizeWebHexColor(null))
    }

    @Test
    fun `web mean hex color ignores unset and strips alpha`() {
        assertEquals(null, webMeanHexColor(0))
        assertEquals("#ddc090", webMeanHexColor(0xFFDDC090.toInt()))
        assertEquals("#030303", webMeanHexColor(0x00030303))
    }

    @Test
    fun `progress write prefers force then ahead comparison`() {
        assertTrue(shouldWriteWebProgress(true, 1, 0, 5, 100))
        assertFalse(shouldWriteWebProgress(false, 1, 0, 5, 100))
        assertTrue(shouldWriteWebProgress(false, 6, 0, 5, 100))
        assertTrue(shouldWriteWebProgress(false, 5, 120, 5, 100))
        assertFalse(shouldWriteWebProgress(false, 5, 100, 5, 100))
    }
    @Test
    fun `web prefs normalize drops unknown values and clamps ranges`() {
        val prefs = normalizeWebPrefs(
            ReaderWebPrefs(
                theme = " PHONE ",
                font = " Kai ",
                fontSize = 99,
                lineHeight = 9.0,
                pageWidth = 100,
                pagePaddingY = 999,
                brightness = 999,
                brightnessTouched = true,
                pageMode = " Horizontal ",
                customBg = " #FFF5F1E8 ",
                customFg = "bad",
                focusMode = false,
            )
        )
        assertEquals("phone", prefs.theme)
        assertEquals("kai", prefs.font)
        assertEquals(32, prefs.fontSize)
        assertEquals(2.8, prefs.lineHeight!!, 1e-9)
        assertEquals(560, prefs.pageWidth)
        assertEquals(120, prefs.pagePaddingY)
        assertEquals(100, prefs.brightness)
        assertEquals(true, prefs.brightnessTouched)
        assertEquals("horizontal", prefs.pageMode)
        assertEquals("#F5F1E8", prefs.customBg)
        assertEquals(null, prefs.customFg)
        assertEquals(false, prefs.focusMode)
        val unknown = normalizeWebPrefs(ReaderWebPrefs(theme = "warm", font = "comic", pageMode = "sideways", lineHeight = Double.NaN, pagePaddingY = -5, brightness = 5))
        assertEquals(null, unknown.theme)
        assertEquals(null, unknown.font)
        assertEquals(null, unknown.pageMode)
        assertEquals(null, unknown.lineHeight)
        assertEquals(0, unknown.pagePaddingY)
        assertEquals(50, unknown.brightness)
        assertEquals(null, unknown.brightnessTouched)
    }

}
