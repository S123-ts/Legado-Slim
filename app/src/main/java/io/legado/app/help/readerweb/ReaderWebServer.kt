package io.legado.app.help.readerweb

import android.content.Context
import io.legado.app.constant.AppLog
import io.legado.app.utils.GSON
import io.legado.app.utils.fromJsonObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

private const val MAX_LINE_BYTES = 8 * 1024
private const val MAX_HEADER_BYTES = 32 * 1024
private const val MAX_BODY_BYTES = 64 * 1024
private const val JSON_CONTENT = "application/json; charset=utf-8"
private const val HTML_CONTENT = "text/html; charset=utf-8"
private const val CSS_CONTENT = "text/css; charset=utf-8"
internal const val READER_WEB_AUTH_COOKIE = "reader_web_auth"
private const val AUTH_COOKIE_MAX_AGE = ReaderWebState.SESSION_TTL_MS / 1000
/** 浏览器扩展 Origin：chrome-extension://<扩展 ID>；用于 CORS 回显与 token 下发判断，防响应头注入。 */
private val EXTENSION_ORIGIN_REGEX = Regex("^chrome-extension://[A-Za-z0-9_-]+$")

internal data class ReaderWebAuthRequest(val password: String? = null)

private class ReaderWebHttpException(val status: Int, message: String) : Exception(message)

internal data class ReaderWebRequest(
    val method: String,
    val path: String,
    val query: Map<String, String>,
    val headers: Map<String, String>,
    val body: ByteArray,
)

internal data class ReaderWebResponse(
    val status: Int,
    val contentType: String,
    val body: ByteArray,
    val extraHeaders: Map<String, String> = emptyMap(),
)

/**
 * 极简局域网 HTTP 服务：只提供 Web看书页面与少量 JSON 接口，不引入额外依赖。
 */
class ReaderWebServer(
    private val context: Context,
    val port: Int = ReaderWebState.DEFAULT_PORT,
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val concurrency = Semaphore(8)
    private var serverSocket: ServerSocket? = null

    @Volatile
    var isRunning: Boolean = false
        private set

    private val indexHtml: ByteArray by lazy {
        context.assets.open("readerweb/index.html").use { it.readBytes() }
    }

    // 内置页与浏览器扩展共用的设计系统样式（assets/readerweb/reader-shared.css）
    private val readerSharedCss: ByteArray by lazy {
        context.assets.open("readerweb/reader-shared.css").use { it.readBytes() }
    }

    fun start() {
        val socket = ServerSocket()
        try {
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(port))
        } catch (e: Exception) {
            runCatching { socket.close() }
            throw e
        }
        serverSocket = socket
        isRunning = true
        scope.launch {
            while (isRunning) {
                val client = try {
                    socket.accept()
                } catch (e: Exception) {
                    if (!isRunning) break
                    delay(50)
                    continue
                }
                scope.launch {
                    concurrency.withPermit { handleClient(client) }
                }
            }
        }
    }

    fun stop() {
        isRunning = false
        runCatching { serverSocket?.close() }
        serverSocket = null
        scope.cancel()
    }

    private suspend fun handleClient(client: Socket) {
        try {
            client.soTimeout = 15000
            val input = BufferedInputStream(client.getInputStream())
            val output = BufferedOutputStream(client.getOutputStream())
            val request = try {
                readRequest(input)
            } catch (e: ReaderWebHttpException) {
                writeResponse(output, jsonResponse(e.status, mapOf("error" to e.message.orEmpty())))
                output.flush()
                return
            } ?: return
            val response = try {
                route(client.inetAddress, request)
            } catch (e: ReaderWebException) {
                jsonResponse(e.status, mapOf("error" to (e.message ?: "error")))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.put("Web看书服务处理请求出错", e)
                jsonResponse(500, mapOf("error" to (e.localizedMessage ?: "server error")))
            }
            writeResponse(
                output,
                response,
                if (request.path.startsWith("/api/")) extensionOrigin(request) else null,
            )
            output.flush()
        } catch (_: Exception) {
            // 客户端断开或超时，直接结束本次连接
        } finally {
            runCatching { client.close() }
        }
    }

    private suspend fun route(remote: InetAddress?, request: ReaderWebRequest): ReaderWebResponse {
        if (!isPrivateLanAddress(remote)) {
            return jsonResponse(403, mapOf("error" to "forbidden"))
        }
        val clientIp = remote?.hostAddress.orEmpty()
        val banRemainingMs = ReaderWebState.ipBanRemainingMs(clientIp)
        if (banRemainingMs > 0) {
            return jsonResponse(
                403,
                mapOf(
                    "error" to "尝试次数过多，请稍后再试",
                    "retryAfter" to (banRemainingMs / 1000),
                ),
            )
        }
        // 通过内网与封禁校验的请求都算一次访问，用于服务空闲自动关闭计时
        ReaderWebState.touchAccess()
        // 浏览器扩展跨源请求的预检（token 走 Authorization 头，不带 Cookie）；仅 /api/* 支持
        if (request.method == "OPTIONS" && request.path.startsWith("/api/")) {
            return ReaderWebResponse(
                204,
                "text/plain; charset=utf-8",
                ByteArray(0),
                mapOf("Access-Control-Max-Age" to "600"),
            )
        }
        val path = request.path
        if (request.method == "GET") {
            readerWebPageRedirectTarget(path)?.let { target ->
                return ReaderWebResponse(
                    302,
                    "text/plain; charset=utf-8",
                    ByteArray(0),
                    mapOf("Location" to target),
                )
            }
            if (path == "/book" || path == "/book/") {
                return ReaderWebResponse(200, HTML_CONTENT, indexHtml)
            }
            if (isReaderWebSharedCssPath(path)) {
                return ReaderWebResponse(200, CSS_CONTENT, readerSharedCss)
            }
        }
        if (request.method == "GET" && path == "/favicon.ico") {
            return ReaderWebResponse(204, "image/x-icon", ByteArray(0))
        }
        if (!path.startsWith("/api/")) {
            return jsonResponse(404, mapOf("error" to "not found"))
        }
        if (request.method == "POST" && path == "/api/auth") {
            if (ReaderWebState.isOnlyLoggedIn()) {
                return jsonResponse(403, mapOf("error" to "仅允许已登录设备访问，已关闭新设备登录"))
            }
            val body = request.body.toString(StandardCharsets.UTF_8)
            val password = GSON.fromJsonObject<ReaderWebAuthRequest>(body)
                .getOrElse { throw ReaderWebException(400, "invalid json") }
                .password?.trim().orEmpty()
            if (password.isNotEmpty() && ReaderWebState.verifyPassword(password)) {
                ReaderWebState.clearAuthFailures(clientIp)
                val session = ReaderWebState.issueSession()
                val authData: Map<String, Any> = if (canExposeAuthToken(request)) {
                    mapOf("ok" to true, "token" to session)
                } else {
                    mapOf("ok" to true)
                }
                return jsonResponse(
                    200,
                    authData,
                    mapOf(
                        "Set-Cookie" to "$READER_WEB_AUTH_COOKIE=$session; " +
                            "Path=/; Max-Age=$AUTH_COOKIE_MAX_AGE; HttpOnly; SameSite=Strict",
                    ),
                )
            }
            if (password.isNotEmpty()) {
                val failedBanMs = ReaderWebState.recordAuthFailure(clientIp)
                if (failedBanMs > 0) {
                    return jsonResponse(403, mapOf("error" to "尝试次数过多，请稍后再试"))
                }
            }
            return jsonResponse(401, mapOf("error" to "wrong password"))
        }
        if (!isAuthorized(request)) {
            return jsonResponse(401, mapOf("error" to "unauthorized"))
        }
        return when {
            request.method == "GET" && path == "/api/books" -> {
                jsonResponse(200, ReaderWebRepository.booksResponse())
            }

            request.method == "GET" && path == "/api/style" -> {
                jsonResponse(200, ReaderWebRepository.styleResponse())
            }

            request.method == "GET" && path == "/api/toc" -> {
                val bookUrl = request.query["bookUrl"].orEmpty()
                if (bookUrl.isBlank()) throw ReaderWebException(400, "bookUrl required")
                jsonResponse(200, ReaderWebRepository.toc(bookUrl))
            }

            request.method == "GET" && path == "/api/content" -> {
                val bookUrl = request.query["bookUrl"].orEmpty()
                if (bookUrl.isBlank()) throw ReaderWebException(400, "bookUrl required")
                val index = request.query["index"]?.toIntOrNull()
                    ?: throw ReaderWebException(400, "index required")
                jsonResponse(200, ReaderWebRepository.content(bookUrl, index))
            }

            // 预加载当前章节前后已下载到本地的章节正文（配合手机端预下载，切换章节免等待）
            request.method == "GET" && path == "/api/preload" -> {
                val bookUrl = request.query["bookUrl"].orEmpty()
                if (bookUrl.isBlank()) throw ReaderWebException(400, "bookUrl required")
                val index = request.query["index"]?.toIntOrNull()
                    ?: throw ReaderWebException(400, "index required")
                jsonResponse(200, ReaderWebRepository.preload(bookUrl, index))
            }

            request.method == "GET" && path == "/api/marks" -> {
                val bookUrl = request.query["bookUrl"].orEmpty()
                if (bookUrl.isBlank()) throw ReaderWebException(400, "bookUrl required")
                jsonResponse(200, ReaderWebRepository.marksResponse(bookUrl))
            }

            request.method == "GET" && path == "/api/aloud" -> {
                jsonResponse(200, ReaderWebRepository.aloudResponse())
            }

            // 网页端与浏览器扩展共用的阅读偏好（主题/字体/字号/行距/页宽/自定义三色/专注）
            request.method == "GET" && path == "/api/prefs" -> {
                jsonResponse(200, ReaderWebRepository.prefsResponse())
            }

            request.method == "POST" && path == "/api/prefs" -> {
                val body = request.body.toString(StandardCharsets.UTF_8)
                val prefs = GSON.fromJsonObject<ReaderWebPrefs>(body)
                    .getOrElse { throw ReaderWebException(400, "invalid json") }
                jsonResponse(200, ReaderWebRepository.savePrefs(prefs))
            }

            // 替换规则：Web 端与浏览器扩展共用的列表/新增修改/删除
            request.method == "GET" && path == "/api/replace-rules" -> {
                jsonResponse(200, ReaderWebRepository.replaceRulesResponse())
            }

            request.method == "POST" && path == "/api/replace-rules/save" -> {
                val body = request.body.toString(StandardCharsets.UTF_8)
                val saveRequest = GSON.fromJsonObject<ReaderWebReplaceRuleRequest>(body)
                    .getOrElse { throw ReaderWebException(400, "invalid json") }
                jsonResponse(200, ReaderWebRepository.saveReplaceRule(saveRequest))
            }

            request.method == "POST" && path == "/api/replace-rules/delete" -> {
                val body = request.body.toString(StandardCharsets.UTF_8)
                val deleteRequest = GSON.fromJsonObject<ReaderWebReplaceRuleIdRequest>(body)
                    .getOrElse { throw ReaderWebException(400, "invalid json") }
                jsonResponse(200, ReaderWebRepository.deleteReplaceRule(deleteRequest))
            }

            request.method == "POST" && path == "/api/replace-rules/mode" -> {
                val body = request.body.toString(StandardCharsets.UTF_8)
                val modeRequest = GSON.fromJsonObject<ReaderWebBookReplaceModeRequest>(body)
                    .getOrElse { throw ReaderWebException(400, "invalid json") }
                jsonResponse(200, ReaderWebRepository.setBookReplaceMode(modeRequest))
            }

            // 当前书全文搜索（只搜已缓存章节，与手机端搜索一致）
            request.method == "GET" && path == "/api/search" -> {
                val bookUrl = request.query["bookUrl"].orEmpty()
                if (bookUrl.isBlank()) throw ReaderWebException(400, "bookUrl required")
                val query = request.query["q"].orEmpty()
                val regex = request.query["regex"] == "1" || request.query["regex"] == "true"
                // start/count 用于分批：前端每次只拉一小批章节，避免一次请求长时间占用手机 CPU
                val start = request.query["start"]?.toIntOrNull() ?: 0
                val count = request.query["count"]?.toIntOrNull() ?: 0
                val limit = request.query["limit"]?.toIntOrNull()
                jsonResponse(
                    200,
                    ReaderWebRepository.search(bookUrl, query, regex, start, count, limit),
                )
            }

            // 替换规则样本预览（真实 Java 正则，与阅读时替换引擎一致）
            request.method == "POST" && path == "/api/replace-rules/preview" -> {
                val body = request.body.toString(StandardCharsets.UTF_8)
                val previewRequest = GSON.fromJsonObject<ReaderWebReplacePreviewRequest>(body)
                    .getOrElse { throw ReaderWebException(400, "invalid json") }
                jsonResponse(200, ReaderWebRepository.replaceRulePreview(previewRequest))
            }

            // AI 写规则：接口配置（key 存手机本机）与生成（服务端代理，只发送描述与样本）
            request.method == "GET" && path == "/api/ai/config" -> {
                jsonResponse(200, ReaderWebRepository.aiConfigResponse())
            }

            request.method == "POST" && path == "/api/ai/config" -> {
                val body = request.body.toString(StandardCharsets.UTF_8)
                val config = GSON.fromJsonObject<ReaderWebAiConfig>(body)
                    .getOrElse { throw ReaderWebException(400, "invalid json") }
                jsonResponse(200, ReaderWebRepository.saveAiConfig(config))
            }

            request.method == "POST" && path == "/api/ai/rule" -> {
                val body = request.body.toString(StandardCharsets.UTF_8)
                val aiRequest = GSON.fromJsonObject<ReaderWebAiRuleRequest>(body)
                    .getOrElse { throw ReaderWebException(400, "invalid json") }
                jsonResponse(200, ReaderWebRepository.aiGenerateRule(aiRequest))
            }

            // Web 端控制手机朗读：暂停/继续/上一句/下一句/上一章/下一章/停止
            request.method == "POST" && path == "/api/aloud" -> {
                val body = request.body.toString(StandardCharsets.UTF_8)
                val aloudRequest = GSON.fromJsonObject<ReaderWebAloudControlRequest>(body)
                    .getOrElse { throw ReaderWebException(400, "invalid json") }
                jsonResponse(200, ReaderWebRepository.controlAloud(aloudRequest))
            }

            request.method == "GET" && path == "/api/progress" -> {
                val bookUrl = request.query["bookUrl"].orEmpty()
                if (bookUrl.isBlank()) throw ReaderWebException(400, "bookUrl required")
                jsonResponse(200, ReaderWebRepository.getProgress(bookUrl))
            }

            request.method == "POST" && path == "/api/progress" -> {
                val body = request.body.toString(StandardCharsets.UTF_8)
                val progressRequest = GSON.fromJsonObject<ReaderWebProgressRequest>(body)
                    .getOrElse { throw ReaderWebException(400, "invalid json") }
                jsonResponse(200, ReaderWebRepository.saveProgress(progressRequest))
            }

            else -> jsonResponse(404, mapOf("error" to "not found"))
        }
    }

    private fun isAuthorized(request: ReaderWebRequest): Boolean {
        val cookie = cookieValue(request.headers["cookie"], READER_WEB_AUTH_COOKIE)
        if (ReaderWebState.isValidSession(cookie)) return true
        val token = headerToken(request.headers) ?: return false
        return ReaderWebState.isValidSession(token)
    }

    /**
     * 扩展（chrome-extension:// 来源）的 Origin 原样回显给 CORS；普通网页返回 null，不下发 CORS 头，
     * 避免任意站点跨源调用 /api/ 接口（尤其 /api/auth 的密码尝试）。
     */
    private fun extensionOrigin(request: ReaderWebRequest): String? {
        val origin = request.headers["origin"]?.trim().orEmpty()
        return origin.takeIf { EXTENSION_ORIGIN_REGEX.matches(it) }
    }

    /**
     * 仅扩展（chrome-extension:// 来源）或无 Origin 的本地/工具请求返回会话 token；
     * 普通网页跨源登录只下发 Cookie，不暴露可复用的 Bearer token。
     */
    private fun canExposeAuthToken(request: ReaderWebRequest): Boolean {
        val origin = request.headers["origin"]?.trim().orEmpty()
        return origin.isEmpty() || extensionOrigin(request) != null
    }

    private fun jsonResponse(
        status: Int,
        data: Any,
        extraHeaders: Map<String, String> = emptyMap(),
    ): ReaderWebResponse {
        val body = GSON.toJson(data).toByteArray(StandardCharsets.UTF_8)
        return ReaderWebResponse(status, JSON_CONTENT, body, extraHeaders)
    }

    private fun writeResponse(
        output: BufferedOutputStream,
        response: ReaderWebResponse,
        corsOrigin: String? = null,
    ) {
        val reason = STATUS_TEXT[response.status] ?: "OK"
        val head = buildString {
            append("HTTP/1.1 ").append(response.status).append(' ').append(reason).append("\r\n")
            append("Content-Type: ").append(response.contentType).append("\r\n")
            append("Content-Length: ").append(response.body.size).append("\r\n")
            append("Connection: close\r\n")
            append("Cache-Control: no-store\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            if (corsOrigin != null) {
                append("Access-Control-Allow-Origin: ").append(corsOrigin).append("\r\n")
                append("Vary: Origin\r\n")
                append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n")
                append("Access-Control-Allow-Headers: Content-Type, Authorization, X-Reader-Token\r\n")
            }
            response.extraHeaders.forEach { (name, value) ->
                append(name).append(": ").append(value.replace("\r", "").replace("\n", "")).append("\r\n")
            }
            append("\r\n")
        }
        output.write(head.toByteArray(StandardCharsets.US_ASCII))
        if (response.status != 204) {
            output.write(response.body)
        }
    }

    private fun readRequest(input: InputStream): ReaderWebRequest? {
        val requestLine = readLine(input) ?: return null
        if (requestLine.isBlank()) return null
        val parts = requestLine.split(' ')
        if (parts.size < 3) throw ReaderWebHttpException(400, "bad request line")
        val method = parts[0].uppercase()
        val target = parts[1]
        val headers = LinkedHashMap<String, String>()
        var headerBytes = 0
        while (true) {
            val line = readLine(input) ?: return null
            if (line.isEmpty()) break
            headerBytes += line.length
            if (headerBytes > MAX_HEADER_BYTES) throw ReaderWebHttpException(431, "headers too large")
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val name = line.substring(0, colon).trim().lowercase()
            val value = line.substring(colon + 1).trim()
            headers[name] = if (headers.containsKey(name)) {
                headers[name] + "," + value
            } else {
                value
            }
        }
        val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
        if (contentLength < 0 || contentLength > MAX_BODY_BYTES) {
            throw ReaderWebHttpException(413, "body too large")
        }
        val body = if (contentLength > 0) {
            val buffer = ByteArray(contentLength)
            readFully(input, buffer) ?: throw ReaderWebHttpException(400, "incomplete body")
            buffer
        } else {
            ByteArray(0)
        }
        val (path, query) = parseRequestTarget(target)
        return ReaderWebRequest(method, path, query, headers, body)
    }

    private fun readLine(input: InputStream): String? {
        val buffer = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (buffer.size() == 0) null else buffer.toString(StandardCharsets.ISO_8859_1)
            }
            if (b == '\n'.code) {
                val bytes = buffer.toByteArray()
                val length = if (bytes.isNotEmpty() && bytes.last() == '\r'.code.toByte()) {
                    bytes.size - 1
                } else {
                    bytes.size
                }
                return String(bytes, 0, length, StandardCharsets.ISO_8859_1)
            }
            if (buffer.size() >= MAX_LINE_BYTES) {
                throw ReaderWebHttpException(431, "line too large")
            }
            buffer.write(b)
        }
    }

    private fun readFully(input: InputStream, buffer: ByteArray): ByteArray? {
        var offset = 0
        while (offset < buffer.size) {
            val read = input.read(buffer, offset, buffer.size - offset)
            if (read <= 0) return null
            offset += read
        }
        return buffer
    }

    companion object {
        private val STATUS_TEXT = mapOf(
            200 to "OK",
            204 to "No Content",
            302 to "Found",
            400 to "Bad Request",
            401 to "Unauthorized",
            403 to "Forbidden",
            404 to "Not Found",
            405 to "Method Not Allowed",
            413 to "Payload Too Large",
            431 to "Request Header Fields Too Large",
            500 to "Internal Server Error",
            502 to "Bad Gateway",
            503 to "Service Unavailable",
        )
    }
}

/** 根路径与 /index.html 统一跳到 /book；内置页不读查询串，旧口令通道已移除。 */
internal fun readerWebPageRedirectTarget(path: String): String? =
    if (path == "/" || path == "/index.html") "/book" else null

/** 共享设计系统样式路径：`/book` 页相对引用（解析为根路径）与 `/book/` 后缀写法都命中。 */
internal fun isReaderWebSharedCssPath(path: String): Boolean =
    path == "/reader-shared.css" || path == "/book/reader-shared.css"

/**
 * 扩展等跨源客户端用请求头携带会话 token：`Authorization: Bearer <token>` 或 `X-Reader-Token`。
 */
internal fun headerToken(headers: Map<String, String>): String? {
    val authorization = headers["authorization"]?.trim().orEmpty()
    if (authorization.startsWith("Bearer ", ignoreCase = true)) {
        return authorization.substring(7).trim().ifEmpty { null }
    }
    return headers["x-reader-token"]?.trim()?.ifEmpty { null }
}

/**
 * 密码认证 Cookie 的值由会话 token 承载（过期时间 + HMAC 签名），不在 Cookie 里放密码。
 */
internal fun cookieValue(cookieHeader: String?, name: String): String? {
    if (cookieHeader.isNullOrBlank()) return null
    for (part in cookieHeader.split(';')) {
        val trimmed = part.trim()
        val eq = trimmed.indexOf('=')
        if (eq <= 0) continue
        if (trimmed.substring(0, eq).trim() == name) {
            return trimmed.substring(eq + 1).trim().ifEmpty { null }
        }
    }
    return null
}

internal fun parseRequestTarget(target: String): Pair<String, Map<String, String>> {    val rawPath = target.substringBefore('?')
    val rawQuery = target.substringAfter('?', "")
    val path = decodeUrlComponent(rawPath)
    val query = LinkedHashMap<String, String>()
    if (rawQuery.isNotEmpty()) {
        rawQuery.split('&').forEach { part ->
            if (part.isEmpty()) return@forEach
            val key = decodeUrlComponent(part.substringBefore('='))
            val value = decodeUrlComponent(part.substringAfter('=', ""))
            if (key.isNotEmpty()) {
                query[key] = value
            }
        }
    }
    return path to query
}

private fun decodeUrlComponent(raw: String): String =
    runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)

internal fun isPrivateLanAddress(address: InetAddress?): Boolean {
    if (address == null) return false
    if (address.isLoopbackAddress || address.isSiteLocalAddress || address.isLinkLocalAddress) {
        return true
    }
    val bytes = address.address
    when {
        address is Inet4Address && bytes.size == 4 -> {
            return isPrivateIpv4(bytes)
        }

        address is Inet6Address && bytes.size == 16 -> {
            // IPv6 唯一本地地址 fc00::/7
            if ((bytes[0].toInt() and 0xFE) == 0xFC) return true
            // IPv4 映射地址 ::ffff:a.b.c.d
            val mappedPrefix = (0..9).all { bytes[it].toInt() == 0 } &&
                (bytes[10].toInt() and 0xFF) == 0xFF &&
                (bytes[11].toInt() and 0xFF) == 0xFF
            if (mappedPrefix) {
                return isPrivateIpv4(byteArrayOf(bytes[12], bytes[13], bytes[14], bytes[15]))
            }
        }
    }
    return false
}

private fun isPrivateIpv4(bytes: ByteArray): Boolean {
    val b0 = bytes[0].toInt() and 0xFF
    val b1 = bytes[1].toInt() and 0xFF
    return when (b0) {
        10 -> true
        127 -> true
        172 -> b1 in 16..31
        192 -> b1 == 168
        169 -> b1 == 254
        else -> false
    }
}
