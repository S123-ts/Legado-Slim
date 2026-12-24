package io.legado.app.model.rank.source.fanqie

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/** 番茄阅读榜请求（独立 OkHttpClient，不复用 legado 全局客户端） */
class FanqieRankApi {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    /**
     * 抓取一个男频分类的阅读榜原始响应。
     * base 由调用方传入（设置项或来源默认地址），只替换 base，查询参数口径固定。
     * 最多 3 次尝试：5xx / 429 / IOException 退避重试（500ms × 次数），4xx 直接失败。
     */
    fun fetchCategory(category: RankCategory, limit: Int, base: String): String {
        val url = buildCategoryUrl(category, limit, base)
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json, text/plain, */*")
            .header("Accept-Charset", "UTF-8")
            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            .header("Referer", "https://fanqienovel.com")
            .header("Origin", "https://fanqienovel.com")
            .build()
        var lastError: IOException? = null
        for (attempt in 1..MAX_ATTEMPTS) {
            try {
                client.newCall(request).execute().use { response ->
                    if (response.isSuccessful) {
                        return response.body.string()
                    }
                    val code = response.code
                    if (code in 500..599 || code == 429) {
                        lastError = IOException("HTTP $code")
                    } else {
                        throw NonRetryableHttpCode(code)
                    }
                }
            } catch (e: NonRetryableHttpCode) {
                throw IOException("HTTP ${e.code}", e)
            } catch (e: IOException) {
                lastError = e
            }
            if (attempt < MAX_ATTEMPTS) {
                try {
                    Thread.sleep(500L * attempt)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw IOException("抓取被中断", e)
                }
            }
        }
        throw IOException("抓取失败(已重试 $MAX_ATTEMPTS 次): ${lastError?.message}", lastError)
    }

    /**
     * 拼榜单请求地址：用 HttpUrl 追加参数，base 自带查询串时也合法（直接拼 "?" 会产生第二个 ?）。
     * 地址非法抛 IOException，由仓库按该分类失败处理。
     */
    internal fun buildCategoryUrl(category: RankCategory, limit: Int, base: String): String {
        val safeLimit = limit.coerceIn(20, 100)
        return base.trim().toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("app_id", "2503")
            ?.addQueryParameter("rank_list_type", "3")
            ?.addQueryParameter("offset", "0")
            ?.addQueryParameter("limit", safeLimit.toString())
            ?.addQueryParameter("category_id", category.subcategoryId.toString())
            ?.addQueryParameter("rank_version", "")
            ?.addQueryParameter("gender", "1")
            ?.addQueryParameter("rankMold", "2")
            ?.build()
            ?.toString()
            ?: throw IOException("榜单地址无效")
    }

    private class NonRetryableHttpCode(val code: Int) : IOException("HTTP $code")

    companion object {
        const val DEFAULT_BASE_URL = "https://fanqienovel.com/api/rank/category/list"
        private const val MAX_ATTEMPTS = 3
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36"
    }
}

/** 第三方 /info 请求（独立客户端；必须跟随 302；无全局拦截器） */
class AuthorMetaApi {

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(false)
        .build()

    fun fetch(bookId: String, base: String): String {
        val url = buildUrl(bookId, base)
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json, text/plain, */*")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("HTTP ${response.code}")
            }
            return response.body.string()
        }
    }

    /** 拼作者信息地址：用 HttpUrl 追加参数，base 自带查询串时也合法；地址非法抛 IOException */
    internal fun buildUrl(bookId: String, base: String): String {
        return base.trim().toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("book_id", bookId)
            ?.build()
            ?.toString()
            ?: throw IOException("作者信息地址无效")
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://fq-book.netsite.cc/info"
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36"
    }
}
