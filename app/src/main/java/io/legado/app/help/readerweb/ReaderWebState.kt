package io.legado.app.help.readerweb

import io.legado.app.constant.PreferKey
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.getPrefString
import io.legado.app.utils.putPrefBoolean
import io.legado.app.utils.putPrefString
import splitties.init.appCtx
import java.net.Inet4Address
import java.net.NetworkInterface
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Web看书的运行状态、短期访问密码、登录会话、IP 失败封禁与局域网地址。
 */
object ReaderWebState {

    const val DEFAULT_PORT = 11222

    /** 访问密码有效期：10 分钟 */
    const val PASSWORD_TTL_MS = 10L * 60 * 1000
    /** 登录成功后的会话有效期：7 天 */
    const val SESSION_TTL_MS = 7L * 24 * 60 * 60 * 1000
    /** 同一 IP 连续输错密码达到此次数即封禁 */
    const val PASSWORD_FAILURE_LIMIT = 5
    /** IP 封禁时长：15 分钟 */
    const val IP_BAN_MS = 15L * 60 * 1000
    /** 超过该时长无局域网访问则自动关闭服务：1 小时 */
    const val IDLE_TIMEOUT_MS = 60L * 60 * 1000

    private const val PASSWORD_LENGTH = 4
    // 去掉 0/O、1/I/l、o 等易混字符
    private const val PASSWORD_CHARS =
        "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789"

    private val random by lazy { SecureRandom() }

    private val passwordLock = Any()
    private var password: String = ""
    private var passwordExpiresAt: Long = 0L

    private val sessionLock = Any()

    private val authLock = Any()
    private val authFailures = HashMap<String, AuthFailure>()

    private class AuthFailure(var count: Int = 0, var bannedUntil: Long = 0L)

    enum class Status { STOPPED, STARTING, RUNNING, FAILED }

    @Volatile
    var status: Status = Status.STOPPED
        private set

    @Volatile
    var lastError: String? = null
        private set

    @Volatile
    var port: Int = DEFAULT_PORT
        private set

    val isRunning: Boolean
        get() = status == Status.RUNNING

    // ---------- 短期访问密码 ----------

    fun currentPassword(): String = synchronized(passwordLock) {
        ensurePasswordLocked(System.currentTimeMillis())
        password
    }

    fun refreshPassword(): String = synchronized(passwordLock) {
        rotatePasswordLocked(System.currentTimeMillis())
    }

    fun passwordRemainingMs(now: Long = System.currentTimeMillis()): Long =
        synchronized(passwordLock) {
            ensurePasswordLocked(now)
            (passwordExpiresAt - now).coerceAtLeast(0L)
        }

    fun verifyPassword(input: String?): Boolean {
        val value = input?.trim().orEmpty()
        if (value.isEmpty()) return false
        return synchronized(passwordLock) {
            ensurePasswordLocked(System.currentTimeMillis())
            password.equals(value, ignoreCase = true)
        }
    }

    private fun ensurePasswordLocked(now: Long) {
        if (password.isEmpty() || now >= passwordExpiresAt) {
            rotatePasswordLocked(now)
        }
    }

    private fun rotatePasswordLocked(now: Long): String {
        val chars = CharArray(PASSWORD_LENGTH) {
            PASSWORD_CHARS[random.nextInt(PASSWORD_CHARS.length)]
        }
        password = String(chars)
        passwordExpiresAt = now + PASSWORD_TTL_MS
        return password
    }

    // ---------- 登录会话（7 天） ----------

    fun issueSession(now: Long = System.currentTimeMillis()): String =
        createSessionToken(sessionSecret(), now)

    fun isValidSession(token: String?, now: Long = System.currentTimeMillis()): Boolean =
        verifySessionToken(sessionSecret(), token, now)

    private fun sessionSecret(): String = synchronized(sessionLock) {
        val saved = appCtx.getPrefString(PreferKey.readerWebSessionSecret)
        if (!saved.isNullOrBlank()) return saved
        val bytes = ByteArray(32)
        random.nextBytes(bytes)
        val secret = bytes.joinToString("") { "%02x".format(it) }
        appCtx.putPrefString(PreferKey.readerWebSessionSecret, secret)
        secret
    }

    // ---------- 同一 IP 连续失败封禁 ----------

    /** 记录一次密码错误，返回该 IP 的封禁剩余毫秒数（未封禁返回 0） */
    fun recordAuthFailure(ip: String, now: Long = System.currentTimeMillis()): Long =
        synchronized(authLock) {
            val state = authFailures.getOrPut(ip) { AuthFailure() }
            if (state.bannedUntil > now) {
                return state.bannedUntil - now
            }
            if (state.bannedUntil != 0L) {
                state.bannedUntil = 0L
                state.count = 0
            }
            state.count++
            if (state.count >= PASSWORD_FAILURE_LIMIT) {
                state.bannedUntil = now + IP_BAN_MS
                IP_BAN_MS
            } else {
                0L
            }
        }

    fun ipBanRemainingMs(ip: String, now: Long = System.currentTimeMillis()): Long =
        synchronized(authLock) {
            val state = authFailures[ip] ?: return 0L
            (state.bannedUntil - now).coerceAtLeast(0L)
        }

    fun clearAuthFailures(ip: String) {
        synchronized(authLock) {
            authFailures.remove(ip)
        }
    }

    fun bannedIpCount(now: Long = System.currentTimeMillis()): Int = synchronized(authLock) {
        val iterator = authFailures.entries.iterator()
        while (iterator.hasNext()) {
            val state = iterator.next().value
            if (state.bannedUntil != 0L && state.bannedUntil <= now) {
                iterator.remove()
            }
        }
        authFailures.values.count { it.bannedUntil > now }
    }

    fun clearAllAuthFailures() {
        synchronized(authLock) {
            authFailures.clear()
        }
    }

    // ---------- 仅允许已登录设备 ----------

    fun isOnlyLoggedIn(): Boolean =
        appCtx.getPrefBoolean(PreferKey.readerWebOnlyLoggedIn, false)

    fun setOnlyLoggedIn(enabled: Boolean) {
        appCtx.putPrefBoolean(PreferKey.readerWebOnlyLoggedIn, enabled)
    }

    // ---------- 朗读高亮（供 Web 端同步显示手机朗读位置） ----------

    /** 朗读游标：章索引 + 章内字符偏移；playing 为 false 表示暂停但保留高亮 */
    data class Aloud(
        val bookUrl: String,
        val chapterIndex: Int,
        val chapterStart: Int,
        val playing: Boolean,
        val updatedAt: Long,
    )

    private const val ALOUD_STALE_MS = 10_000L

    private val aloudLock = Any()
    private var aloud: Aloud? = null

    fun updateAloud(bookUrl: String, chapterIndex: Int, chapterStart: Int) =
        synchronized(aloudLock) {
            aloud = Aloud(
                bookUrl = bookUrl,
                chapterIndex = chapterIndex,
                chapterStart = chapterStart,
                playing = aloud?.playing ?: true,
                updatedAt = System.currentTimeMillis(),
            )
        }

    /** 播放期心跳：长段落可能数十秒没有进度回调，续期避免被 [currentAloud] 判成过期残留；传 bookUrl 时只续期同一本书 */
    fun touchAloud(now: Long = System.currentTimeMillis(), bookUrl: String? = null) =
        synchronized(aloudLock) {
            val value = aloud ?: return@synchronized
            if (value.playing && (bookUrl == null || value.bookUrl == bookUrl)) {
                aloud = value.copy(updatedAt = now)
            }
        }

    fun setAloudPlaying(playing: Boolean) {
        synchronized(aloudLock) {
            aloud = aloud?.copy(playing = playing, updatedAt = System.currentTimeMillis())
        }
    }

    fun clearAloud() {
        synchronized(aloudLock) { aloud = null }
    }

    /** 朗读中且超过 [ALOUD_STALE_MS] 无游标更新视为异常残留；暂停态保留高亮不过期 */
    fun currentAloud(now: Long = System.currentTimeMillis()): Aloud? = synchronized(aloudLock) {
        val value = aloud ?: return@synchronized null
        if (value.playing && now - value.updatedAt > ALOUD_STALE_MS) null else value
    }

    // ---------- 访问活跃时间（无访问自动关闭） ----------

    @Volatile
    private var lastAccessAt: Long = 0L

    /** 服务启动/重启时重置访问计时，避免启动即被判空闲 */
    fun resetAccess(now: Long = System.currentTimeMillis()) {
        lastAccessAt = now
    }

    /** 记录一次访问（服务端在通过内网与封禁校验后调用） */
    fun touchAccess(now: Long = System.currentTimeMillis()) {
        lastAccessAt = now
    }

    fun isIdleTimeout(now: Long = System.currentTimeMillis()): Boolean {
        val last = lastAccessAt
        return last > 0L && now - last >= IDLE_TIMEOUT_MS
    }

    // ---------- 状态与地址 ----------

    fun markStarting() {
        lastError = null
        status = Status.STARTING
        resetAccess()
    }

    fun markRunning(port: Int) {
        this.port = port
        lastError = null
        status = Status.RUNNING
    }

    fun markFailed(message: String?) {
        lastError = message?.takeIf { it.isNotBlank() } ?: "unknown"
        status = Status.FAILED
    }

    fun markStopped() {
        status = Status.STOPPED
    }

    /**
     * 局域网可访问的 IPv4 地址，Wi-Fi 网卡优先。
     */
    fun lanAddresses(): List<String> {
        val found = ArrayList<Pair<Int, String>>()
        val interfaces = runCatching { NetworkInterface.getNetworkInterfaces() }
            .getOrNull() ?: return emptyList()
        for (ni in interfaces.toList()) {
            val usable = runCatching { ni.isUp && !ni.isLoopback }.getOrDefault(false)
            if (!usable) continue
            val name = ni.name.orEmpty().lowercase()
            val priority = when {
                name.startsWith("wlan") || name.startsWith("wifi") -> 0
                name.startsWith("eth") || name.startsWith("ap") -> 1
                name.startsWith("rndis") || name.startsWith("swlan") -> 2
                else -> 3
            }
            for (addr in ni.inetAddresses.toList()) {
                if (addr is Inet4Address && addr.isSiteLocalAddress && !addr.isLoopbackAddress) {
                    val host = addr.hostAddress ?: continue
                    if (host.isNotBlank() && found.none { it.second == host }) {
                        found.add(priority to host)
                    }
                }
            }
        }
        return found.sortedBy { it.first }.map { it.second }
    }

    fun urls(): List<String> {
        val currentPort = port
        return lanAddresses().map { "http://$it:$currentPort/book" }
    }
}

private fun hmacSha256Hex(key: String, message: String): String {
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(key.toByteArray(StandardCharsets.UTF_8), "HmacSHA256"))
    val bytes = mac.doFinal(message.toByteArray(StandardCharsets.UTF_8))
    return bytes.joinToString("") { "%02x".format(it) }
}

private fun signSessionExpiry(secret: String, expiry: Long): String =
    hmacSha256Hex(secret, "legado-reader-web-session:$expiry")

/** 会话 Cookie 值：过期时间戳 + HMAC 签名，无状态、跨服务重启有效 */
internal fun createSessionToken(secret: String, now: Long): String {
    val expiry = now + ReaderWebState.SESSION_TTL_MS
    return "$expiry.${signSessionExpiry(secret, expiry)}"
}

internal fun verifySessionToken(secret: String, token: String?, now: Long): Boolean {
    if (token.isNullOrBlank()) return false
    val dot = token.indexOf('.')
    if (dot <= 0 || dot >= token.length - 1) return false
    val expiry = token.substring(0, dot).toLongOrNull() ?: return false
    if (now >= expiry) return false
    val expected = signSessionExpiry(secret, expiry).toByteArray(StandardCharsets.UTF_8)
    val actual = token.substring(dot + 1).toByteArray(StandardCharsets.UTF_8)
    return MessageDigest.isEqual(expected, actual)
}
