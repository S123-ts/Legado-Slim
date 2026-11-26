package io.legado.app.model

import android.content.Context
import io.legado.app.constant.IntentAction
import io.legado.app.service.DownloadService
import io.legado.app.utils.startService
import java.net.URLDecoder

object Download {

    private val illegalFileNameChars = Regex("""[\\/:*?"<>|\u0000-\u001f\u007f]""")

    /**
     * 下载文件名统一净化：先解码一次，再去路径、非法字符和首尾空白/点。
     * 网页 Content-Disposition 完全由外部控制，不能直接交给系统下载器。
     */
    fun sanitizeFileName(raw: String?): String {
        val decoded = runCatching {
            URLDecoder.decode(raw.orEmpty(), "UTF-8")
        }.getOrDefault(raw.orEmpty())
        val base = decoded.substringAfterLast('/').substringAfterLast('\\')
        val cleaned = illegalFileNameChars.replace(base, "_").trim().trim('.')
        val safe = cleaned.ifBlank { "download" }
        return if (safe.length <= 120) safe else {
            val extension = safe.substringAfterLast('.', "")
            val suffix = if (extension.length in 1..10) ".$extension" else ""
            safe.take(120 - suffix.length) + suffix
        }
    }

    fun start(
        context: Context,
        url: String,
        fileName: String,
        isAppUpdate: Boolean = false,
        expectedSha256: String = ""
    ) {
        context.startService<DownloadService> {
            action = IntentAction.start
            putExtra("url", url)
            putExtra("fileName", sanitizeFileName(fileName))
            putExtra("isAppUpdate", isAppUpdate)
            putExtra("expectedSha256", expectedSha256)
        }
    }

}
