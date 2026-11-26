package io.legado.app.help.storage

import io.legado.app.data.entities.Cookie
import io.legado.app.help.http.CookieStore
import io.legado.app.utils.GSON
import io.legado.app.utils.fromJsonArray
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

class CookieBackupCompatibilityTest {

    @Test
    fun persistentCookiesRoundTripAsJson() {
        val cookies = listOf(
            Cookie("example.com", "sid=one"),
            Cookie("another.example", "token=two"),
        )

        assertEquals(
            cookies,
            GSON.fromJsonArray<Cookie>(GSON.toJson(cookies)).getOrThrow(),
        )
    }

    @Test
    fun restoredCookieValuesOverrideByNameAndPreserveOthers() {
        val merged = CookieStore.mergeCookieValues(
            "sid=old; keep=yes",
            "sid=new; added=one",
        )

        assertEquals(
            mapOf("sid" to "new", "keep" to "yes", "added" to "one"),
            CookieStore.cookieToMap(merged),
        )
    }

    @Test
    fun cookieBackupEncryptionUsesProvidedPassword() {
        val aes = BackupAES("backup-password")
        val json = """[{"url":"example.com","cookie":"sid=one"}]"""

        assertEquals(json, aes.decryptStr(aes.encryptBase64(json)))
    }

    @Test
    fun sensitiveConfigEncryptionRoundTripKeepsPlainJsonDetectable() {
        val aes = BackupAES("backup-password")
        val json = """[{"bookSourceUrl":"https://example.com","header":"{\"Cookie\":\"sid=one\"}"}]"""
        val encrypted = aes.encryptBase64(json)

        assertTrue(BackupAES.looksLikePlainJson(json))
        assertFalse(BackupAES.looksLikePlainJson(encrypted))
        assertEquals(json, aes.decryptStr(encrypted))
    }

    @Test
    fun sensitiveConfigV2EncryptionUsesSaltAndIsDetectable() {
        val json = """[{"bookSourceUrl":"https://example.com","header":"token"}]"""
        val first = BackupCryptoV2.encrypt("backup-password", json)
        val second = BackupCryptoV2.encrypt("backup-password", json)

        assertTrue(BackupCryptoV2.isV2(first))
        assertFalse(BackupAES.looksLikePlainJson(first))
        assertTrue(first != second)
        assertEquals(json, BackupCryptoV2.decrypt("backup-password", first))
    }

    @Test
    fun v2KeyDerivationMatchesStandardPbkdf2HmacSha256() {
        val password = "backup-password"
        val salt = ByteArray(16) { it.toByte() }
        val expected = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(password.toCharArray(), salt, 120_000, 128))
            .encoded
        assertArrayEquals(expected, BackupCryptoV2.deriveKey(password, salt))
    }

    @Test
    fun cookieBackupParserRejectsNullFieldsBeforeRestore() {
        assertEquals(
            listOf(Cookie("example.com", "sid=one")),
            parseCookieBackup("""[{"url":"example.com","cookie":"sid=one"}]"""),
        )
        assertThrows(IllegalArgumentException::class.java) {
            parseCookieBackup("""[{"url":null,"cookie":"sid=one"}]""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            parseCookieBackup("""[{"url":"example.com","cookie":null}]""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            parseCookieBackup("""[{"url":1,"cookie":"sid=one"}]""")
        }
    }

    @Test
    fun cookieBackupIsEncryptedAndRestoresThroughCookieStore() {
        val backup = projectFile("src/main/java/io/legado/app/help/storage/Backup.kt").readText()
        val restore = projectFile("src/main/java/io/legado/app/help/storage/Restore.kt").readText()
        val cookieStore = projectFile(
            "src/main/java/io/legado/app/help/http/CookieStore.kt"
        ).readText()
        val config = projectFile(
            "src/main/java/io/legado/app/help/storage/BackupConfig.kt"
        ).readText()
        assertTrue(backup.contains("private suspend fun backup("))
        assertTrue(restore.contains("private suspend fun restore("))
        val backupFunction = backup.substringAfter("private suspend fun backup(")
            .substringBefore("private suspend fun writeListToJson")
        val restoreFunction = restore.substringAfter("private suspend fun restore(")
            .substringBefore("private inline fun <reified T> fileToListT")
        val contentIsEnabled = config.substringAfter("internal fun contentIsEnabled(")
            .substringBefore("fun saveIgnoreConfig")

        assertTrue(backupFunction.contains("aes.encryptBase64(GSON.toJson(appDb.cookieDao.all))"))
        assertTrue(backupFunction.contains("BackupConfig.cookieContentKey in enabledContentKeys"))
        assertTrue(backupFunction.contains("val password = LocalConfig.password"))
        assertTrue(backupFunction.contains("password.isNullOrBlank()"))
        assertTrue(backupFunction.contains("val aes = BackupAES(password)"))
        assertTrue(
            backupFunction.indexOf("password.isNullOrBlank()") <
                backupFunction.indexOf("LocalConfig.lastBackup = System.currentTimeMillis()")
        )
        assertTrue(restoreFunction.contains("!BackupConfig.ignoreCookies"))
        assertTrue(restoreFunction.contains("val password = LocalConfig.password"))
        assertTrue(restoreFunction.contains("password.isNullOrBlank()"))
        assertTrue(restoreFunction.contains("val aes = BackupAES(password)"))
        assertTrue(restoreFunction.contains("aes.decryptStr(file.readText())"))
        assertTrue(
            restoreFunction.indexOf("val restoredCookies") <
                restoreFunction.indexOf("fileToListT<Book>")
        )
        assertTrue(restoreFunction.contains("CookieStore.restoreCookie(cookie.url, cookie.cookie)"))
        assertTrue(cookieStore.contains("internal fun restoreCookie"))
        assertTrue(cookieStore.contains("private fun saveCookie"))
        val saveCookie = cookieStore.substringAfter("private fun saveCookie").substringBefore(
            "fun setWebCookie"
        )
        assertTrue(saveCookie.contains("appDb.cookieDao.insert"))
        assertTrue(saveCookie.contains("CacheManager.putMemory"))
        assertTrue(
            saveCookie.indexOf("appDb.cookieDao.insert") <
                saveCookie.indexOf("CacheManager.putMemory")
        )
        assertTrue(contentIsEnabled.contains("if (key == cookieContentKey)"))
        assertTrue(contentIsEnabled.contains("ignoreConfig[key] == false"))
    }

    private fun projectFile(pathInApp: String): File =
        sequenceOf(File(pathInApp), File("app/$pathInApp"))
            .first(File::isFile)
}
