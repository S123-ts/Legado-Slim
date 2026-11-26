package io.legado.app.help.storage

import cn.hutool.crypto.symmetric.AES
import io.legado.app.utils.MD5Utils

class BackupAES(password: String?) : AES(
    MD5Utils.md5Encode(password.orEmpty()).encodeToByteArray(0, 16)
) {

    companion object {

        /**
         * 恢复端用来区分旧版明文 JSON 与新版密文。
         * base64 字符集不含 [ 和 {，因此不会误判。
         */
        fun looksLikePlainJson(raw: String): Boolean {
            val text = raw.trimStart()
            return text.startsWith('[') || text.startsWith('{')
        }
    }
}
