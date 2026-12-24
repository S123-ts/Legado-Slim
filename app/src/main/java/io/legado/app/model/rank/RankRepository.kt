package io.legado.app.model.rank

import androidx.room.withTransaction
import io.legado.app.R
import io.legado.app.constant.AppLog
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.data.entities.RankAuthorMeta
import io.legado.app.data.entities.RankBook
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.getPrefInt
import io.legado.app.utils.getPrefLong
import io.legado.app.utils.getPrefString
import io.legado.app.utils.getPrefStringSet
import io.legado.app.utils.putPrefLong
import io.legado.app.utils.putPrefString
import io.legado.app.utils.runOnUI
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import splitties.init.appCtx
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 榜单抓取 / 作者信息补齐 / 数据库同步编排（通用壳：只通过 RankSource 接口访问来源）。
 * 所有网络任务跑在单例 scope 内（不随页面销毁中断）；
 * 补齐与同步共用 AtomicBoolean 互斥（tryLock 语义，失败即让路）。
 */
object RankRepository {

    const val RANK_META_TOP_N = 50

    private const val CATEGORY_INTERVAL_MS = 500L
    private const val META_INTERVAL_MS = 2000L
    private const val MAX_CONSECUTIVE_FAILURES = 3
    private const val RATING_REFRESH_MS = 5L * 24 * 60 * 60 * 1000
    private const val COOLDOWN_MS = 5L * 60 * 1000

    const val PREF_LAST_REFRESH = "rankLastRefreshTime"
    const val PREF_LAST_AUTO_REFRESH_DATE = "rankLastAutoRefreshDate"
    const val PREF_META_SYNC_TIME = "rankMetaSyncTime"
    const val PREF_META_COOLDOWN_UNTIL = "rankMetaCooldownUntil"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val source: RankSource get() = RankSources.current()

    private val _refreshing = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = _refreshing.asStateFlow()

    /** 刷新完成/失败提示（一次性事件） */
    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val events: SharedFlow<String> = _events.asSharedFlow()

    /** 数据库同步（手动、走服务地址）进行中 */
    private val _syncing = MutableStateFlow(false)
    val syncing: StateFlow<Boolean> = _syncing.asStateFlow()

    /** 抓取进度：(已完成分类数, 本轮已选分类数)；仅刷新期间有意义 */
    private val _progress = MutableStateFlow(0 to 0)
    val progress: StateFlow<Pair<Int, Int>> = _progress.asStateFlow()

    private var refreshJob: Job? = null
    private var enrichJob: Job? = null
    private val metaRunning = AtomicBoolean(false)

    data class MetaBatchResult(
        val updated: Int,
        val removed: Int,
        val failed: Int,
        val requested: Int,
        val remaining: Int,
        val stoppedByFailure: Boolean
    )

    fun fetchSize(): Int = appCtx.getPrefInt(PreferKey.rankFetchSize, 70).coerceIn(20, 100)

    fun rankApiUrl(): String = appCtx.getPrefString(PreferKey.rankApiUrl).orEmpty().trim()
        .ifEmpty { source.defaultApiUrl }

    fun metaApiUrl(): String = appCtx.getPrefString(PreferKey.rankMetaApiUrl).orEmpty().trim()
        .ifEmpty { source.defaultMetaApiUrl }

    fun dbSyncUrl(): String = appCtx.getPrefString(PreferKey.rankDbSyncUrl).orEmpty().trim()

    /** 上次成功同步的服务端水位（毫秒 epoch；0=从未同步） */
    fun lastSyncTime(): Long = appCtx.getPrefLong(PREF_META_SYNC_TIME, 0L)

    /** 已选分类 id（未设置=当前来源全部分类；显式空集合=空） */
    fun selectedCategoryIds(): Set<String> =
        RankCategorySelection.selectedIds(
            appCtx.getPrefStringSet(PreferKey.rankSelectedCategories)?.toSet(),
            source.categories
        )

    /** 已选分类（按来源 categories 顺序；空表示一个都不选） */
    fun selectedCategories(): List<RankCategoryDef> =
        RankCategorySelection.selectedCategories(
            appCtx.getPrefStringSet(PreferKey.rankSelectedCategories)?.toSet(),
            source.categories
        )

    fun selectedCategoryCount(): Int = selectedCategoryIds().size

    fun lastRefreshTime(): Long = appCtx.getPrefLong(PREF_LAST_REFRESH, 0L)

    /** 当天自动刷新标记（本地日期 yyyy-MM-dd）；每天只自动触发一次 */
    fun lastAutoRefreshDate(): String = appCtx.getPrefString(PREF_LAST_AUTO_REFRESH_DATE).orEmpty()

    fun today(): String = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date())

    fun isValidHttpUrl(url: String): Boolean = url.isNotBlank() && url.toHttpUrlOrNull() != null

    /**
     * 串行抓取当前来源的已选分类：失败不中断其余分类；至少 1 类成功才更新刷新时间。
     * 未选择任何分类时直接 toast 并返回（不发请求、不写库、不盖刷新时间）。
     * @param fromAuto 是否为进入榜单页时的自动触发；只有自动触发才写当天标记（手动刷新不影响每日自动刷新判断）
     * @return 是否真正启动了刷新任务；返回 false 时调用方需自行复位下拉刷新指示器
     */
    fun refreshAll(fromAuto: Boolean = false): Boolean {
        if (refreshJob?.isActive == true) return false
        val categories = selectedCategories()
        if (categories.isEmpty()) {
            // 自动触发也记当天：未选分类时不在每次进页面重复 toast
            if (fromAuto) {
                appCtx.putPrefString(PREF_LAST_AUTO_REFRESH_DATE, today())
            }
            appCtx.toastOnUi(R.string.rank_categories_empty)
            return false
        }
        refreshJob = scope.launch {
            _refreshing.value = true
            _progress.value = 0 to categories.size
            if (fromAuto) {
                // 自动触发即记当天：失败也不反复自动重试（成功才更新 rankLastRefreshTime）
                appCtx.putPrefString(PREF_LAST_AUTO_REFRESH_DATE, today())
            }
            try {
                enrichJob?.cancel()
                val limit = fetchSize()
                var success = 0
                val failedNames = ArrayList<String>()
                for ((index, category) in categories.withIndex()) {
                    val ok = try {
                        fetchAndSave(category, limit)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        AppLog.put("榜单分类[${category.displayName}]抓取失败: ${e.message}", e)
                        false
                    }
                    if (ok) success++ else failedNames.add(category.displayName)
                    _progress.value = (index + 1) to categories.size
                    if (index < categories.size - 1) {
                        delay(CATEGORY_INTERVAL_MS)
                    }
                }
                if (success > 0) {
                    appCtx.putPrefLong(PREF_LAST_REFRESH, System.currentTimeMillis())
                }
                val hasCache = lastRefreshTime() > 0
                val message = when {
                    failedNames.isEmpty() -> appCtx.getString(
                        R.string.rank_refresh_done, success, categories.size
                    )

                    success == 0 && fromAuto && hasCache -> appCtx.getString(
                        R.string.rank_refresh_auto_failed
                    )

                    success == 0 -> appCtx.getString(R.string.rank_refresh_failed, categories.size)

                    else -> appCtx.getString(
                        R.string.rank_refresh_done_partial,
                        success,
                        categories.size,
                        failedNames.joinToString("、")
                    )
                }
                AppLog.put("榜单刷新完成: $message")
                _events.tryEmit(message)
            } finally {
                _progress.value = 0 to 0
                _refreshing.value = false
            }
            enrichMeta()
        }
        return true
    }

    private suspend fun fetchAndSave(category: RankCategoryDef, limit: Int): Boolean {
        val src = source
        val page = src.fetchPage(category, limit, rankApiUrl()) ?: return false
        val bookIds = page.books.map { it.bookId }.filter { it.isNotBlank() }
        if (bookIds.isEmpty()) return false
        val oldTimes = appDb.rankBookDao.existingCreateTimes(src.id, category.id, bookIds)
        if (oldTimes.isNotEmpty()) {
            val map = oldTimes.associateBy { it.bookId }
            page.books.forEach { book ->
                val old = map[book.bookId]
                if (old != null && old.createTime > 0) {
                    book.createTime = old.createTime
                }
            }
        }
        // 来源 parser 不负责 sourceId，由壳层落库前统一盖章
        page.books.forEach { it.sourceId = src.id }
        val complete = page.totalNum > 0 &&
            page.books.size.toLong() >= minOf(page.totalNum, limit.toLong())
        appDb.rankBookDao.upsert(page.books)
        if (complete) {
            appDb.rankBookDao.pruneStale(src.id, category.id, bookIds)
        }
        return true
    }

    /** 自动补齐：按阅读人数降序前 50 名内的待补书；受开关、冷却期与互斥约束 */
    fun enrichMeta() {
        if (!source.supportsAuthorMeta) return
        if (!appCtx.getPrefBoolean(PreferKey.rankAutoMeta, true)) return
        if (_refreshing.value) return
        if (System.currentTimeMillis() < appCtx.getPrefLong(PREF_META_COOLDOWN_UNTIL, 0L)) return
        if (enrichJob?.isActive == true) return
        if (!metaRunning.compareAndSet(false, true)) return
        enrichJob = scope.launch {
            try {
                val result = runMetaBatch()
                AppLog.put(
                    "自动补作者信息: 更新 ${result.updated}, 跳过 ${result.removed}, " +
                        "失败 ${result.failed}, 仍待补 ${result.remaining}"
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.put("自动补作者信息出错: ${e.message}", e)
            } finally {
                metaRunning.set(false)
            }
        }
    }

    /**
     * 设置页「数据库同步」手动触发：从 rankDbSyncUrl 指定的服务同步榜单数据。
     * 同步范围：rank_books / rank_author_meta 等，**排除 rank_blocked**（拉黑只在本机）。
     * 服务端协议/返回格式见方案 §13.6；与自动补齐共用 metaRunning 互斥。
     * @return false 表示已有补齐/同步任务在跑；地址为空/非法时提示并返回 true（不发请求）
     */
    fun syncAll(): Boolean {
        val url = dbSyncUrl()
        if (!isValidHttpUrl(url)) {
            appCtx.toastOnUi(R.string.rank_db_sync_url_missing)
            return true
        }
        if (!metaRunning.compareAndSet(false, true)) return false
        _syncing.value = true
        appCtx.toastOnUi(R.string.rank_db_sync_running)
        scope.launch {
            try {
                val result = syncFromService(url)
                val oldWatermark = lastSyncTime()
                if (result.watermark > oldWatermark) {
                    appCtx.putPrefLong(PREF_META_SYNC_TIME, result.watermark)
                }
                // 同步落库即视为本地已有缓存：写刷新时间，避免进榜单页时误判空缓存反复自动抓取
                if (result.count > 0) {
                    appCtx.putPrefLong(PREF_LAST_REFRESH, System.currentTimeMillis())
                }
                appCtx.toastOnUi(appCtx.getString(R.string.rank_db_sync_done, result.count))
                AppLog.put(
                    "数据库同步完成: 同步 ${result.count} 条, 水位 $oldWatermark → " +
                        "${appCtx.getPrefLong(PREF_META_SYNC_TIME, 0L)}"
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 同步地址里可能带 ?token=：message 与 throwable 的原始 message 都可能泄露，
                // 这里只记录脱敏文案与异常类名，不把原异常对象交给 AppLog。
                val safeMessage = e.message?.replace(Regex("(token=)[^&\\s]+"), "$1***")
                AppLog.put("数据库同步出错: $safeMessage (${e.javaClass.simpleName})")
                appCtx.toastOnUi(R.string.rank_db_sync_failed)
            } finally {
                _syncing.value = false
                metaRunning.set(false)
            }
        }
        return true
    }

    data class SyncResult(val count: Int, val watermark: Long)

    /**
     * 数据库同步（按方案 §14.2 已定协议）：GET <url>?sourceId=<id>&since=<ts>，
     * 返回 {"books":[...],"metas":[...]}；只 upsert rank_books / rank_author_meta（带 sourceId），
     * **绝不触碰 rank_blocked**；失败抛异常由 syncAll catch，不删本地行、不盖同步时间。
     * @return 同步条数 + 服务端水位（books[].fetchedAt 最大值；无书籍为 0）
     */
    private suspend fun syncFromService(url: String): SyncResult {
        val src = source
        val httpUrl = url.toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("sourceId", src.id)
            ?.addQueryParameter("since", lastSyncTime().toString())
            ?.build() ?: throw IOException("同步地址无效")
        val request = Request.Builder()
            .url(httpUrl)
            .header("Accept", "application/json")
            .build()
        val body = syncClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            response.body.string()
        }
        val payload = RankSyncParser.parse(body, src.id)
            ?: throw IOException("数据库同步响应格式无效")
        appDb.rankBookDao.upsert(payload.books)
        if (payload.metas.isNotEmpty()) {
            appDb.rankAuthorMetaDao.upsertAll(payload.metas)
        }
        return SyncResult(
            count = payload.books.size + payload.metas.size,
            watermark = RankSyncParser.watermark(payload)
        )
    }

    private val syncClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    /** 补齐一轮：按阅读人数降序取前 50 名内的待补书，严格串行每本间隔 2 秒 */
    private suspend fun runMetaBatch(): MetaBatchResult {
        val allBooks = rankedBooks()
        val candidates = pendingMetaBooks(allBooks.take(RANK_META_TOP_N)).take(RANK_META_TOP_N)
        var updated = 0
        var removed = 0
        var failed = 0
        var consecutiveFailures = 0
        var stoppedByFailure = false
        for ((index, book) in candidates.withIndex()) {
            val result = try {
                source.fetchAuthorMeta(book.bookId, metaApiUrl())
                    ?: MetaParseResult.LineFailure("当前来源不支持作者信息")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                MetaParseResult.LineFailure(e.message ?: "网络错误")
            }
            when (result) {
                is MetaParseResult.Ok -> {
                    saveMeta(book, result)
                    updated++
                    consecutiveFailures = 0
                }

                is MetaParseResult.BookRemoved -> {
                    markMetaUnavailable(book.bookId)
                    removed++
                    consecutiveFailures = 0
                }

                is MetaParseResult.LineFailure -> {
                    failed++
                    consecutiveFailures++
                    AppLog.put("作者信息补全失败: bookId=${book.bookId}, 原因=${result.reason}")
                }
            }
            if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
                stoppedByFailure = true
                appCtx.putPrefLong(PREF_META_COOLDOWN_UNTIL, System.currentTimeMillis() + COOLDOWN_MS)
                break
            }
            if (index < candidates.size - 1) {
                delay(META_INTERVAL_MS)
            }
        }
        val remaining = pendingMetaBooks(allBooks).size
        return MetaBatchResult(updated, removed, failed, candidates.size, remaining, stoppedByFailure)
    }

    /**
     * 落库（照 FQXS BookMetaEnricher.updateRows）：
     * 性别只在首次取时写（第三方判未知按频道兜底为男，本 App 只有男频）；
     * 评分只覆盖非空值，但无论有无有效评分都盖 ratingCheckedTime。
     */
    private suspend fun saveMeta(book: RankBook, meta: MetaParseResult.Ok) {
        val now = System.currentTimeMillis()
        val sourceId = source.id
        val current = appDb.rankAuthorMetaDao.get(sourceId, book.bookId)
            ?: RankAuthorMeta(sourceId = sourceId, bookId = book.bookId)
        var gender = current.authorGender
        var genderChecked = current.genderCheckedTime
        if (genderChecked == 0L) {
            gender = meta.gender ?: book.gender
            genderChecked = now
        }
        var rating = current.rating
        if (meta.rating != null) {
            rating = meta.rating
        }
        appDb.rankAuthorMetaDao.upsert(
            current.copy(
                authorGender = gender,
                rating = rating,
                genderCheckedTime = genderChecked,
                ratingCheckedTime = now
            )
        )
    }

    /** 书已下架：两个检查时间都盖当前时间（避免反复请求），原有性别/评分保留 */
    private suspend fun markMetaUnavailable(bookId: String) {
        val now = System.currentTimeMillis()
        val sourceId = source.id
        val current = appDb.rankAuthorMetaDao.get(sourceId, bookId)
            ?: RankAuthorMeta(sourceId = sourceId, bookId = bookId)
        appDb.rankAuthorMetaDao.upsert(
            current.copy(
                genderCheckedTime = now,
                ratingCheckedTime = now
            )
        )
    }

    /** 已选分类内的榜单行去重（按阅读人数降序；同 bookId 保留热度最高/名次最好的一行） */
    private suspend fun rankedBooks(): List<RankBook> {
        val selected = selectedCategoryIds()
        if (selected.isEmpty()) return emptyList()
        return appDb.rankBookDao.getAllReadBooks(source.id)
            .filter { it.categoryCode in selected }
            .distinctBy { it.bookId }
    }

    /** 筛出待补（性别未取过 / 评分未取过或超 5 天） */
    private suspend fun pendingMetaBooks(books: List<RankBook>): List<RankBook> {
        if (books.isEmpty()) return emptyList()
        val sourceId = source.id
        val bookIds = books.map { it.bookId }
        val metas = bookIds.chunked(500)
            .flatMap { appDb.rankAuthorMetaDao.getByBookIds(sourceId, it) }
            .associateBy { it.bookId }
        val threshold = System.currentTimeMillis() - RATING_REFRESH_MS
        return books.filter { needsMeta(metas[it.bookId], threshold) }
    }

    private fun needsMeta(meta: RankAuthorMeta?, threshold: Long): Boolean {
        if (meta == null) return true
        if (meta.genderCheckedTime == 0L) return true
        return meta.ratingCheckedTime == 0L || meta.ratingCheckedTime < threshold
    }

    /**
     * 清理榜单缓存：只清 rank_books + rank_author_meta，不动 rank_blocked；
     * 两张表在同一事务内清理（中途取消不会留下半清状态）；同时清刷新时间、当天自动刷新标记、
     * 同步水位（否则下次增量同步拉不回已清空的数据）与作者信息冷却标记（否则清缓存后补齐被旧冷却挡住）。
     */
    suspend fun clearCache() {
        appDb.withTransaction {
            appDb.rankBookDao.clearAll()
            appDb.rankAuthorMetaDao.clearAll()
        }
        appCtx.putPrefLong(PREF_LAST_REFRESH, 0L)
        appCtx.putPrefString(PREF_LAST_AUTO_REFRESH_DATE, "")
        appCtx.putPrefLong(PREF_META_SYNC_TIME, 0L)
        appCtx.putPrefLong(PREF_META_COOLDOWN_UNTIL, 0L)
    }

    /** 清理缓存（跑在仓库单例 scope，不随页面销毁取消）；清理完成后在 UI 线程回调 */
    fun clearCacheAsync(onDone: () -> Unit = {}) {
        scope.launch {
            try {
                clearCache()
                runOnUI { onDone() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.put("清理榜单缓存出错: ${e.message}", e)
            }
        }
    }
}
