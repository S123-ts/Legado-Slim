package io.legado.app.help.storage

import io.legado.app.utils.GSON
import java.io.File
import java.security.MessageDigest

/**
 * 备份完整性清单：只记录顶层 json 配置的 SHA-256。
 * 与 Backup/Restore 解耦，避免 JVM 单元测试触发 Android 静态初始化。
 */
internal object BackupManifest {

    const val NAME = "backup-manifest.json"

    fun write(backupRoot: File, paths: List<String>): File? {
        val hashes = LinkedHashMap<String, String>()
        paths.forEach { path ->
            val file = File(path)
            if (file.isFile && file.extension.equals("json", ignoreCase = true)) {
                file.name.takeIf { it != NAME }?.let { name ->
                    hashes[name] = sha256(file)
                }
            }
        }
        if (hashes.isEmpty()) return null
        return File(backupRoot, NAME).apply {
            writeText(GSON.toJson(hashes))
        }
    }

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count <= 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
