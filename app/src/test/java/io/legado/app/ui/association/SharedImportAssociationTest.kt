package io.legado.app.ui.association

import io.legado.app.constant.AppPattern.jsFileRegex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SharedImportAssociationTest {

    @Test
    fun `one click import blocks literal private hosts but allows public ones`() {
        assertTrue(ImportUrlGuard.isBlockedHost("127.0.0.1"))
        assertTrue(ImportUrlGuard.isBlockedHost("192.168.1.6"))
        assertTrue(ImportUrlGuard.isBlockedHost("10.0.0.1"))
        assertTrue(ImportUrlGuard.isBlockedHost("169.254.169.254"))
        assertTrue(ImportUrlGuard.isBlockedHost("localhost"))
        assertTrue(ImportUrlGuard.isBlockedHost("[::1]"))
        assertTrue(ImportUrlGuard.isBlockedHost("0x7f000001"))
        assertTrue(ImportUrlGuard.isBlockedHost("2130706433"))
        assertFalse(ImportUrlGuard.isBlockedHost("example.com"))
        assertFalse(ImportUrlGuard.isBlockedHost("1.1.1.1"))
        // 纯十六进制字母的普通域名不应被误判为 IP，也不应在主线程触发 DNS
        assertFalse(ImportUrlGuard.isBlockedHost("cafe.babe"))
    }

    @Test
    fun `shared text extracts exactly one http url for online import`() {
        assertEquals(
            "https://example.com/source.json?group=1",
            extractSharedImportUrl("书源\nhttps://example.com/source.json?group=1")
        )
        assertEquals(
            "HTTP://example.com/source.json",
            extractSharedImportUrl("HTTP://example.com/source.json")
        )
        assertEquals(
            "https://例子.测试/source.json",
            extractSharedImportUrl("https://例子.测试/source.json")
        )
        assertEquals(
            "https://example.com/source.json",
            extractSharedImportUrl("请导入（https://example.com/source.json）。")
        )
        assertEquals(
            "https://en.wikipedia.org/wiki/Function_(mathematics)",
            extractSharedImportUrl("https://en.wikipedia.org/wiki/Function_(mathematics)")
        )
        assertEquals(
            "https://example.com/source.json",
            extractSharedImportUrl("https://example.com/source.json https://")
        )
        assertNull(extractSharedImportUrl("ftp://example.com/source.json"))
        assertNull(extractSharedImportUrl("https://one.example/a https://two.example/b"))
        assertNull(extractSharedImportUrl("{\"url\":\"https://example.com/source.json\"}"))
        assertNull(
            extractSharedImportUrl(
                """{"bookSourceUrl":"https://source.example","bookSourceComment":"文档 https://docs.example"}"""
            )
        )
        assertNull(extractSharedImportUrl("https://"))
    }

    @Test
    fun `share import accepts supported json book and archive mime types`() {
        assertTrue(isSupportedSharedImportMimeType("text/plain"))
        assertTrue(isSupportedSharedImportMimeType("text/*"))
        assertTrue(isSupportedSharedImportMimeType("application/json"))
        assertTrue(isSupportedSharedImportMimeType("APPLICATION/JSON"))
        assertFalse(isSupportedSharedImportMimeType("application/javascript"))
        assertTrue(isSupportedSharedImportMimeType("application/octet-stream"))
        assertTrue(isSupportedSharedImportMimeType("application/epub+zip"))
        assertTrue(isSupportedSharedImportMimeType("application/pdf"))
        assertTrue(isSupportedSharedImportMimeType("application/zip"))
        assertTrue(isSupportedSharedImportMimeType("application/x-zip-compressed"))
        assertFalse(isSupportedSharedImportMimeType("image/png"))
        assertFalse(isSupportedSharedImportMimeType(null))
    }

    private fun projectFile(pathInApp: String): String =
        sequenceOf(File(pathInApp), File("app/$pathInApp"))
            .firstOrNull(File::isFile)
            ?.readText()
            ?: error("Missing project file: $pathInApp")
}

