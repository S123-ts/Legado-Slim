package io.legado.app.help.storage

import cn.hutool.core.codec.Base64
import cn.hutool.crypto.symmetric.AES
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * 备份敏感配置的 v2 加密：PBKDF2WithHmacSHA256 + 随机盐，密文带版本前缀。
 *
 * 旧备份（明文 JSON 或 v1 MD5 密文）由 Restore.readBackupText 继续兼容，
 * 这里只负责新写入的数据，不改变 cookies/servers 等既有加密格式。
 */
object BackupCryptoV2 {

    private const val PREFIX = "LEGADO_V2:"
    private const val SALT_BYTES = 16
    private const val KEY_BITS = 128
    private const val ITERATIONS = 120_000

    fun isV2(text: String): Boolean = text.startsWith(PREFIX)

    fun encrypt(password: String, plain: String): String {
        val salt = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }
        val cipher = BackupAesV2(password, salt).encryptBase64(plain)
        return PREFIX + Base64.encode(salt) + ":" + cipher
    }

    fun decrypt(password: String, text: String): String {
        require(isV2(text)) { "不是 v2 加密备份" }
        val body = text.removePrefix(PREFIX)
        val separator = body.indexOf(':')
        require(separator > 0) { "v2 加密备份格式错误" }
        val salt = Base64.decode(body.substring(0, separator))
        require(salt.size == SALT_BYTES) { "v2 加密备份盐值错误" }
        return BackupAesV2(password, salt).decryptStr(body.substring(separator + 1))
    }

    /**
     * 自行实现 PBKDF2-HMAC-SHA256：Android API 23/24/25 的 SecretKeyFactory
     * 不提供 PBKDF2WithHmacSHA256，用 Mac 实现才能覆盖 release 的 minSdk 23。
     */
    internal fun deriveKey(password: String, salt: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(password.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        val hLen = mac.macLength
        val keyLength = KEY_BITS / 8
        val blocks = (keyLength + hLen - 1) / hLen
        val output = ByteArray(keyLength)
        var offset = 0
        for (index in 1..blocks) {
            mac.update(salt)
            mac.update(
                byteArrayOf(
                    (index ushr 24).toByte(),
                    (index ushr 16).toByte(),
                    (index ushr 8).toByte(),
                    index.toByte()
                )
            )
            var u = mac.doFinal()
            val t = u.copyOf()
            for (round in 2..ITERATIONS) {
                u = mac.doFinal(u)
                for (i in t.indices) {
                    t[i] = (t[i].toInt() xor u[i].toInt()).toByte()
                }
            }
            val count = minOf(hLen, keyLength - offset)
            System.arraycopy(t, 0, output, offset, count)
            offset += count
        }
        return output
    }

    private class BackupAesV2(password: String, salt: ByteArray) : AES(deriveKey(password, salt))
}
