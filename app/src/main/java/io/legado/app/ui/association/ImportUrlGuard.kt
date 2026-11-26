package io.legado.app.ui.association

import android.net.Uri
import java.net.InetAddress

/**
 * legado:// / yuedu:// 一键导入的外部输入防护。
 *
 * 只拦字面 IP 与本机域名，不解析普通域名，避免在主线程发起 DNS；
 * 域名被劫持指向内网属于残余风险，需要网络层方案才能完全覆盖。
 */
internal object ImportUrlGuard {

    // 只把真正的 IP 字面量交给 InetAddress，避免把 a.b.c 这类普通域名误判成 IP 而在主线程触发 DNS
    private val ipLiteral = Regex(
        """^(?:0[xX][0-9a-fA-F]{1,8}|\d{1,10})(?:\.(?:0[xX][0-9a-fA-F]{1,2}|\d{1,3})){0,3}$"""
    )

    fun isAllowed(raw: String?): Boolean {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return false
        val uri = runCatching { Uri.parse(text) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase().orEmpty()
        if (scheme != "http" && scheme != "https") return false
        val host = uri.host?.trim().orEmpty()
        if (host.isEmpty()) return false
        return !isBlockedHost(host)
    }

    internal fun isBlockedHost(host: String): Boolean {
        val normalized = host.lowercase().trim().removePrefix("[").removeSuffix("]")
        if (normalized == "localhost" ||
            normalized.endsWith(".localhost") ||
            normalized.endsWith(".local") ||
            normalized.endsWith(".internal")
        ) {
            return true
        }
        // 普通域名不在这里做 DNS 解析；数字/十六进制/IPv6 字面量必须在拦截范围内
        if (!ipLiteral.matches(normalized) && !normalized.contains(':')) return false
        val address = runCatching { InetAddress.getByName(normalized) }.getOrNull()
            ?: return true
        if (address.isLoopbackAddress || address.isLinkLocalAddress ||
            address.isSiteLocalAddress || address.isAnyLocalAddress ||
            address.isMulticastAddress
        ) {
            return true
        }
        // IPv4 映射的 IPv6 地址（::ffff:127.0.0.1）同样要按 IPv4 判断
        val bytes = address.address
        if (bytes.size == 16 && bytes.take(10).all { it == 0.toByte() } &&
            bytes[10] == 0xff.toByte() && bytes[11] == 0xff.toByte()
        ) {
            val embedded = InetAddress.getByAddress(bytes.copyOfRange(12, 16))
            return embedded.isLoopbackAddress || embedded.isLinkLocalAddress ||
                embedded.isSiteLocalAddress || embedded.isAnyLocalAddress
        }
        return false
    }
}
