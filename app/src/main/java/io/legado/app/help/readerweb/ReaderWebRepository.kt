package io.legado.app.help.readerweb

import io.legado.app.constant.BookType
import io.legado.app.constant.EventBus
import io.legado.app.utils.GSON
import io.legado.app.utils.fromJsonObject
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import android.os.SystemClock
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.data.entities.BookProgress
import io.legado.app.data.entities.ReplaceRule
import io.legado.app.help.DefaultData
import io.legado.app.help.LifecycleHelp
import io.legado.app.help.book.BookHelp
import io.legado.app.help.book.ContentProcessor
import io.legado.app.help.config.ReplacePreviewConfig
import io.legado.app.help.book.isAudio
import io.legado.app.help.book.isImage
import io.legado.app.help.book.isLocal
import io.legado.app.help.book.isNotShelf
import io.legado.app.help.book.isPdf
import io.legado.app.help.book.isType
import io.legado.app.help.book.update
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.model.ReadAloud
import io.legado.app.model.ReadBook
import io.legado.app.model.localBook.LocalBook
import io.legado.app.model.webBook.WebBook
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.utils.postEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import splitties.init.appCtx
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException

class ReaderWebException(val status: Int, message: String) : Exception(message)

data class ReaderWebBookItem(
    val bookUrl: String,
    val name: String,
    val author: String,
    val durChapterIndex: Int,
    val durChapterPos: Int,
    val durChapterTitle: String?,
    val durChapterTime: Long,
    val totalChapterNum: Int,
    val local: Boolean,
)

data class ReaderWebBooksResponse(val books: List<ReaderWebBookItem>)

data class ReaderWebChapterItem(val index: Int, val title: String)

data class ReaderWebTocResponse(
    val bookUrl: String,
    val name: String,
    val author: String,
    val chapters: List<ReaderWebChapterItem>,
    val durChapterIndex: Int,
    val durChapterPos: Int,
    val durChapterTitle: String?,
)

data class ReaderWebContentResponse(
    val bookUrl: String,
    val index: Int,
    val title: String,
    val content: String,
    val totalChapters: Int,
)

/** 预加载返回的单章正文（已按与 /api/content 相同的替换规则处理，偏移口径一致）。 */
data class ReaderWebPreloadChapter(
    val index: Int,
    val title: String,
    val content: String,
)

/** GET /api/preload 响应：围绕 index 的已缓存章节正文 + 仍在后台预下载的章节号。 */
data class ReaderWebPreloadResponse(
    val bookUrl: String,
    val index: Int,
    val totalChapters: Int,
    val radius: Int,
    val chapters: List<ReaderWebPreloadChapter>,
    val pending: List<Int> = emptyList(),
)

/** 单次预加载下发正文的总字符上限，防止一次响应过大占用网页内存。 */
private const val MAX_PRELOAD_CHARS = 400_000

data class ReaderWebProgressRequest(
    val bookUrl: String? = null,
    val durChapterIndex: Int? = null,
    val durChapterPos: Int? = null,
    val durChapterTitle: String? = null,
    /** 由手机进度同步或排版调整引起的回写，不作为电脑端自主阅读位置记忆 */
    val fromSync: Boolean = false,
    /** 仅记录电脑端阅读位置，不改写手机/共享阅读进度（听书手动翻页脱离跟随时使用） */
    val markOnly: Boolean = false,
    /** 手动同步到手机位置时允许将共享进度回退到该位置（不受「读得更多」限制） */
    val force: Boolean = false,
)

data class ReaderWebProgress(
    val bookUrl: String,
    val durChapterIndex: Int,
    val durChapterPos: Int,
    val durChapterTitle: String?,
    val durChapterTime: Long,
)

data class ReaderWebProgressResponse(val progress: ReaderWebProgress)

data class ReaderWebAloudResponse(
    val active: Boolean,
    val bookUrl: String? = null,
    val chapterIndex: Int = -1,
    val chapterStart: Int = 0,
    val playing: Boolean = false,
)

/** Web 端控制手机朗读的请求体，action 取 [normalizeAloudControlAction] 支持的取值；fromHere 需带目标位置。 */
data class ReaderWebAloudControlRequest(
    val action: String? = null,
    val bookUrl: String? = null,
    val chapterIndex: Int? = null,
    val chapterStart: Int? = null,
)

/**
 * 归一化 Web 端朗读控制动作（忽略大小写与首尾空白），未知动作返回 null。
 * 支持：pause / resume / toggle / prev / next / prevChapter / nextChapter / stop / fromHere / start。
 */
internal fun normalizeAloudControlAction(raw: String?): String? =
    when (raw?.trim()?.lowercase()) {
        "pause" -> "pause"
        "resume" -> "resume"
        "toggle" -> "toggle"
        "prev" -> "prev"
        "next" -> "next"
        "prevchapter" -> "prevChapter"
        "nextchapter" -> "nextChapter"
        "stop" -> "stop"
        "fromhere" -> "fromHere"
        "start" -> "start"
        else -> null
    }

/** 手机端当前阅读配色；背景为图片时 bg 取图片平均色（未算过则为空，由网页沿用已有配色）。 */
data class ReaderWebStyleResponse(
    val bg: String? = null,
    val fg: String? = null,
    val accent: String? = null,
)

private val WEB_HEX_COLOR_REGEX = Regex("^#(?:[0-9a-fA-F]{6}|[0-9a-fA-F]{8})$")

/** 网页端/扩展共用的阅读偏好（仅存可改项，手机地址等客户端私有项不同步） */
data class ReaderWebPrefs(
    val theme: String? = null,
    val font: String? = null,
    val fontSize: Int? = null,
    val lineHeight: Double? = null,
    val pageWidth: Int? = null,
    val pagePaddingY: Int? = null,
    val brightness: Int? = null,
    /** 用户是否手动调过亮度；false/null 时前端按默认 100 显示，旧版默认 90 不再生效 */
    val brightnessTouched: Boolean? = null,
    val pageMode: String? = null,
    val customBg: String? = null,
    val customFg: String? = null,
    val customAccent: String? = null,
    val focusMode: Boolean? = null,
)

/** GET/POST /api/prefs 响应：updatedAt=0 且 prefs=null 表示服务端还没有保存过偏好 */
data class ReaderWebPrefsResponse(
    val updatedAt: Long = 0,
    val prefs: ReaderWebPrefs? = null,
)

/** Web 端与浏览器扩展管理替换规则时的单条规则视图 */
data class ReaderWebReplaceRuleItem(
    val id: Long,
    val name: String,
    val pattern: String,
    val replacement: String,
    val isRegex: Boolean,
    val isEnabled: Boolean,
    val scope: String? = null,
    val bookUrl: String? = null,
    val scopeContent: Boolean = true,
    val scopeTitle: Boolean = false,
    val scopeSource: Boolean = false,
)

/** 当前书替换净化模式（Web 端与手机端共用） */
data class ReaderWebBookReplaceState(
    val useReplaceRule: Boolean = true,
    val manualReplaceRuleEnabled: Boolean = false,
    val selectedRuleIds: List<Long> = emptyList(),
)

/** 设置当前书替换净化模式请求 */
data class ReaderWebBookReplaceModeRequest(
    val useReplaceRule: Boolean? = null,
    val manualReplaceRuleEnabled: Boolean? = null,
    val selectedRuleIds: List<Long>? = null,
)

/** 当前书替换净化模式的最终落库值（由 [resolveBookReplaceMode] 算出） */
data class ReaderWebBookReplaceModeState(
    val useReplaceRule: Boolean,
    val manualReplaceRuleEnabled: Boolean,
    val selectedRuleIds: List<Long>,
)

/**
 * 计算 /api/replace-rules/mode 的最终状态，口径与 App 内 ReplacePurifyDialog 一致：
 * - 总开关以请求为准：显式传 false 时不得被手动模式回写成 true；
 * - 请求未传总开关且手动模式生效（选中列表非空）时自动开启总开关，避免手动规则静默无效；
 * - 选中规则为空时手动模式不生效。
 */
internal fun resolveBookReplaceMode(
    currentUseReplaceRule: Boolean,
    currentManualReplaceRuleEnabled: Boolean,
    currentSelectedRuleIds: List<Long>,
    request: ReaderWebBookReplaceModeRequest,
): ReaderWebBookReplaceModeState {
    val selected = request.selectedRuleIds?.distinct() ?: currentSelectedRuleIds
    val manual = request.manualReplaceRuleEnabled ?: currentManualReplaceRuleEnabled
    val manualEnabled = manual && selected.isNotEmpty()
    val use = request.useReplaceRule
        ?: if (manualEnabled) true else currentUseReplaceRule
    return ReaderWebBookReplaceModeState(use, manualEnabled, selected)
}

/** GET /api/replace-rules 与保存/删除后的统一响应 */
data class ReaderWebReplaceRulesResponse(
    val rules: List<ReaderWebReplaceRuleItem>,
    val bookReplace: ReaderWebBookReplaceState? = null,
)

/** 新增/修改替换规则请求：id 为空或 <=0 表示新建，未传字段沿用原值或默认值 */
data class ReaderWebReplaceRuleRequest(
    val id: Long? = null,
    val name: String? = null,
    val pattern: String? = null,
    val replacement: String? = null,
    val isRegex: Boolean? = null,
    val isEnabled: Boolean? = null,
    val scope: String? = null,
    val bookUrl: String? = null,
)

/** 删除替换规则请求 */
data class ReaderWebReplaceRuleIdRequest(val id: Long? = null)

/** 当前书全文搜索的单条命中：offset/length 为处理后正文（与 /api/content 的 content 同口径）内的字符偏移 */
data class ReaderWebSearchMatch(
    val index: Int,
    val chapterTitle: String,
    val offset: Int,
    val length: Int,
    val snippet: String,
    val snippetOffset: Int,
)

/**
 * GET /api/search 响应：只搜索已缓存章节。
 * 支持分批搜索：searchedChapters/skippedChapters/matches 均为本批数据，
 * nextStart 为下一批起始位置（章节列表下标），done=true 表示已到书末或命中上限。
 */
data class ReaderWebSearchResponse(
    val bookUrl: String,
    val query: String,
    val regex: Boolean,
    val totalChapters: Int,
    val searchedChapters: Int,
    val skippedChapters: Int,
    val matches: List<ReaderWebSearchMatch>,
    val truncated: Boolean = false,
    val nextStart: Int = 0,
    val done: Boolean = true,
)

/** 替换规则样本预览请求/响应：用真实替换引擎试跑，供 AI 生成或手工编辑时确认误伤范围 */
data class ReaderWebReplacePreviewRequest(
    val pattern: String? = null,
    val replacement: String? = null,
    val isRegex: Boolean? = null,
    val sample: String? = null,
)

data class ReaderWebReplacePreviewResponse(
    val matched: Boolean,
    val before: String,
    val after: String,
)

/** AI 写规则接口配置请求（apiKey 不回显；clearKey=true 清除已存 key） */
data class ReaderWebAiConfig(
    val baseUrl: String? = null,
    val model: String? = null,
    val apiKey: String? = null,
    val clearKey: Boolean? = null,
)

data class ReaderWebAiConfigResponse(
    val baseUrl: String = "",
    val model: String = "",
    val hasKey: Boolean = false,
    val keyHint: String = "",
)

/** AI 生成规则请求：用户描述 + 样本片段（只把样本发给 AI，不发整章/整本书） */
data class ReaderWebAiRuleRequest(
    val description: String? = null,
    val sample: String? = null,
    val bookName: String? = null,
)

data class ReaderWebAiRuleResponse(
    val name: String,
    val pattern: String,
    val replacement: String,
    val isRegex: Boolean,
)

private const val MAX_SEARCH_QUERY = 200
private const val MAX_SEARCH_MATCHES = 200
private const val SNIPPET_RADIUS = 20
private const val MAX_RULE_PATTERN = 500
private const val MAX_RULE_REPLACEMENT = 200
private const val MAX_PREVIEW_SAMPLE = 5000
private const val PREVIEW_TIMEOUT_MS = 1000L
private const val SEARCH_REGEX_STEP_TIMEOUT_MS = 1000L
private const val SEARCH_REGEX_BUDGET_MS = 10_000L
/** 分批搜索：单批最多章节数与单批处理时长上限，避免一次请求长时间占用手机 CPU */
private const val MAX_SEARCH_BATCH_CHAPTERS = 200
private const val SEARCH_BATCH_BUDGET_MS = 4_000L
/** 同时运行的正则任务上限：灾难性回溯的线程无法可靠中断，只能放弃并限制数量 */
private const val MAX_REGEX_WORKERS = 4
private const val MAX_AI_DESC = 500
private const val MAX_AI_SAMPLE = 800
private const val MAX_AI_MODEL = 100
private const val MAX_AI_KEY = 500
private const val MAX_AI_BASE_URL = 300
private const val AI_PREFS_FILE = "reader_web_ai"
private const val KEY_AI_BASE_URL = "baseUrl"
private const val KEY_AI_MODEL = "model"
private const val KEY_AI_API_KEY = "apiKey"

private const val WEB_PREFS_FILE = "reader_web_prefs_sync"
private const val KEY_WEB_PREFS_JSON = "prefs"
private const val KEY_WEB_PREFS_TIME = "updatedAt"
private val WEB_PREFS_THEMES = setOf("phone", "auto", "light", "dark", "sepia", "green", "custom")
private val WEB_PREFS_FONTS = setOf("sans", "serif", "kai", "hei")
private val WEB_PREFS_PAGE_MODES = setOf("vertical", "horizontal")

/** 校验并归一化前端提交的偏好；未知主题/字体/翻页方式或越界值丢弃对应字段，颜色统一成 #RRGGBB。 */
internal fun normalizeWebPrefs(input: ReaderWebPrefs): ReaderWebPrefs = ReaderWebPrefs(
    theme = input.theme?.trim()?.lowercase()?.takeIf { it in WEB_PREFS_THEMES },
    font = input.font?.trim()?.lowercase()?.takeIf { it in WEB_PREFS_FONTS },
    fontSize = input.fontSize?.coerceIn(14, 32),
    lineHeight = input.lineHeight?.takeIf { it.isFinite() }?.coerceIn(1.4, 2.8),
    pageWidth = input.pageWidth?.coerceIn(560, 1100),
    pagePaddingY = input.pagePaddingY?.coerceIn(0, 120),
    brightness = input.brightness?.coerceIn(50, 100),
    brightnessTouched = input.brightnessTouched,
    pageMode = input.pageMode?.trim()?.lowercase()?.takeIf { it in WEB_PREFS_PAGE_MODES },
    customBg = normalizeWebHexColor(input.customBg),
    customFg = normalizeWebHexColor(input.customFg),
    customAccent = normalizeWebHexColor(input.customAccent),
    focusMode = input.focusMode,
)

/** 规范化网页可用颜色：6 位原样返回，8 位 #AARRGGBB 取后 6 位 RRGGBB，其他返回 null。 */
internal fun normalizeWebHexColor(raw: String?): String? {
    val hex = raw?.trim()?.takeIf { WEB_HEX_COLOR_REGEX.matches(it) } ?: return null
    return if (hex.length == 9) "#" + hex.substring(3) else hex
}

/** 图片背景的平均色（[ReadBookConfig.bgMeanColor]）转网页颜色：0 表示尚未计算，返回 null。 */
internal fun webMeanHexColor(meanColor: Int): String? =
    if (meanColor == 0) null else "#" + (meanColor and 0xFFFFFF).toString(16).padStart(6, '0')

/**
 * 比较两处阅读进度谁更靠前：章节更大优先，同章内字符位置更大优先。
 * 用于手机与电脑之间「按读得更多的那边为准」合并。
 */
internal fun isProgressAhead(
    index: Int,
    pos: Int,
    baseIndex: Int,
    basePos: Int,
): Boolean = index > baseIndex || (index == baseIndex && pos > basePos)

/** 是否把网页进度回写为共享进度：手动同步 force 直接覆盖，否则按「读得更多」合并。 */
internal fun shouldWriteWebProgress(
    force: Boolean,
    index: Int,
    pos: Int,
    baseIndex: Int,
    basePos: Int,
): Boolean = force || isProgressAhead(index, pos, baseIndex, basePos)

/**
 * Web看书服务的数据读写：书架、目录、正文与进度回写。
 */
object ReaderWebRepository {

    private val tocMutex = Mutex()

    /** 同一时刻只跑一个搜索批次，避免连续点搜索时多路正文处理同时抢 CPU */
    private val searchMutex = Mutex()

    /**
     * Web 端用户输入正则（搜索/规则预览）的隔离执行器：
     * 守护线程 + 有界并发，超时后放弃线程并返回 400；不复用 App 内替换引擎的超时路径
     * （那条路径会弹 Toast、写崩溃日志并在 3 秒后重启 App）。
     */
    private val regexExecutor = ThreadPoolExecutor(
        0,
        MAX_REGEX_WORKERS,
        60L,
        TimeUnit.SECONDS,
        SynchronousQueue<Runnable>(),
        ThreadFactory { runnable ->
            Thread(runnable, "readerweb-regex").apply { isDaemon = true }
        },
    )

    private fun <T> runRegexWithTimeout(
        timeoutMs: Long,
        timeoutMessage: String,
        block: () -> T,
    ): T {
        val future = try {
            regexExecutor.submit(Callable { block() })
        } catch (_: RejectedExecutionException) {
            throw ReaderWebException(503, "正则任务繁忙，请稍后重试")
        }
        return try {
            future.get(timeoutMs.coerceAtLeast(1L), TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            future.cancel(true)
            throw ReaderWebException(400, timeoutMessage)
        } catch (e: ExecutionException) {
            val cause = e.cause
            when (cause) {
                is ReaderWebException -> throw cause
                // 含非法 $ 分组引用等，交给调用方转成 400 文案
                is RuntimeException -> throw cause
                // Error（如正则递归过深 StackOverflowError）不外抛，避免拖垮 Web 服务
                else -> throw ReaderWebException(
                    400,
                    cause?.message?.let { "正则执行失败：$it" } ?: "正则执行失败",
                )
            }
        } catch (_: InterruptedException) {
            future.cancel(true)
            Thread.currentThread().interrupt()
            throw ReaderWebException(400, timeoutMessage)
        }
    }

    private val aiHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    private fun Book.readableInBrowser(): Boolean =
        isType(BookType.text) && !isAudio && !isImage && !isPdf

    suspend fun booksResponse(): ReaderWebBooksResponse {
        val books = appDb.bookDao.all
            .filter { !it.isNotShelf && it.readableInBrowser() }
            .sortedByDescending { it.durChapterTime }
            .map {
                ReaderWebBookItem(
                    bookUrl = it.bookUrl,
                    name = it.name,
                    author = it.author,
                    durChapterIndex = it.durChapterIndex,
                    durChapterPos = it.durChapterPos,
                    durChapterTitle = it.durChapterTitle,
                    durChapterTime = it.durChapterTime,
                    totalChapterNum = it.totalChapterNum,
                    local = it.isLocal,
                )
            }
        return ReaderWebBooksResponse(books)
    }

    suspend fun toc(bookUrl: String): ReaderWebTocResponse {
        val book = appDb.bookDao.getBook(bookUrl)
            ?: throw ReaderWebException(404, "书籍不存在")
        var chapters = appDb.bookChapterDao.getChapterList(bookUrl)
        if (chapters.isEmpty()) {
            chapters = refreshToc(book)
        }
        val visible = chapters.filter { !it.isVolume }.ifEmpty { chapters }
        return ReaderWebTocResponse(
            bookUrl = book.bookUrl,
            name = book.name,
            author = book.author,
            chapters = visible.map { ReaderWebChapterItem(it.index, it.title) },
            durChapterIndex = book.durChapterIndex,
            durChapterPos = book.durChapterPos,
            durChapterTitle = book.durChapterTitle,
        )
    }

    private suspend fun refreshToc(book: Book): List<BookChapter> = tocMutex.withLock {
        appDb.bookChapterDao.getChapterList(book.bookUrl)
            .takeIf { it.isNotEmpty() }
            ?.let { return@withLock it }
        val toc: List<BookChapter> = if (book.isLocal) {
            try {
                LocalBook.getChapterList(book)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw ReaderWebException(500, "读取本地目录失败：${e.localizedMessage}")
            }
        } else {
            val source = appDb.bookSourceDao.getBookSource(book.origin)
                ?: throw ReaderWebException(502, "未找到对应书源")
            try {
                if (book.tocUrl.isBlank()) {
                    WebBook.getBookInfoAwait(source, book)
                }
                WebBook.getChapterListAwait(source, book).getOrThrow()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw ReaderWebException(502, "加载目录失败：${e.localizedMessage}")
            }
        }
        if (toc.isEmpty()) {
            throw ReaderWebException(500, "目录为空")
        }
        appDb.bookChapterDao.delByBook(book.bookUrl)
        appDb.bookChapterDao.insert(*toc.toTypedArray())
        book.update()
        toc
    }

    suspend fun content(bookUrl: String, index: Int): ReaderWebContentResponse {
        val book = appDb.bookDao.getBook(bookUrl)
            ?: throw ReaderWebException(404, "书籍不存在")
        if (book.isPdf) {
            throw ReaderWebException(400, "暂不支持 PDF")
        }
        if (appDb.bookChapterDao.getChapterList(bookUrl).isEmpty()) {
            refreshToc(book)
        }
        val chapter = appDb.bookChapterDao.getChapter(bookUrl, index)
            ?: throw ReaderWebException(404, "章节不存在")
        val raw = rawContent(book, chapter)
            ?: throw ReaderWebException(502, "获取正文失败")
        // 与手机端排版共用同一条处理链（含手动替换规则），保证两端字符偏移口径一致
        val (title, bookContent) = ReadBook.processChapterContent(book, chapter, raw)
        val total = appDb.bookChapterDao.getChapterCount(bookUrl)
        // 网页端读到这一章时，让手机按同一阅读位置预下载前后章节（与手机阅读页 preDownload 同口径）
        ReaderWebPreloader.ensureAround(book, index)
        return ReaderWebContentResponse(
            bookUrl = bookUrl,
            index = index,
            title = title.ifBlank { chapter.title },
            content = bookContent.toString(),
            totalChapters = total,
        )
    }

    /**
     * 围绕 [index] 预加载已缓存到本地的章节正文（只读本地缓存，不阻塞等待网络），
     * 未缓存的章节交给 [ReaderWebPreloader] 在后台按设置项 preDownloadNum 下载，本次响应里列入 pending。
     * 已缓存章节与 /api/content 走同一条处理链，保证标题/正文替换与字符偏移口径一致。
     */
    suspend fun preload(bookUrl: String, index: Int): ReaderWebPreloadResponse {
        val book = appDb.bookDao.getBook(bookUrl)
            ?: throw ReaderWebException(404, "书籍不存在")
        if (book.isPdf) {
            throw ReaderWebException(400, "暂不支持 PDF")
        }
        if (appDb.bookChapterDao.getChapterList(bookUrl).isEmpty()) {
            refreshToc(book)
        }
        val total = appDb.bookChapterDao.getChapterCount(bookUrl)
        if (index < 0 || (total > 0 && index >= total)) {
            throw ReaderWebException(400, "index out of range")
        }
        val radius = ReaderWebPreloader.radius()
        if (radius <= 0) {
            return ReaderWebPreloadResponse(bookUrl, index, total, 0, emptyList())
        }
        val chapters = ArrayList<ReaderWebPreloadChapter>(radius * 2)
        val pending = ArrayList<Int>(radius * 2)
        var budget = MAX_PRELOAD_CHARS
        val indexes = buildList {
            for (d in 1..radius) {
                val next = index + d
                if (next < total) add(next)
            }
            for (d in 1..radius) {
                val prev = index - d
                if (prev >= 0) add(prev)
            }
        }
        for (i in indexes) {
            val chapter = appDb.bookChapterDao.getChapter(bookUrl, i) ?: continue
            if (chapter.isVolume) continue
            if (!BookHelp.hasContent(book, chapter)) {
                pending.add(chapter.index)
                continue
            }
            if (budget <= 0) continue
            val raw = BookHelp.getContent(book, chapter) ?: continue
            val (title, content) = ReadBook.processChapterContent(book, chapter, raw)
            val text = content.toString()
            if (text.length > budget) continue
            budget -= text.length
            chapters.add(
                ReaderWebPreloadChapter(
                    index = chapter.index,
                    title = title.ifBlank { chapter.title },
                    content = text,
                )
            )
        }
        ReaderWebPreloader.ensureAround(book, index)
        return ReaderWebPreloadResponse(bookUrl, index, total, radius, chapters, pending)
    }

    private suspend fun rawContent(book: Book, chapter: BookChapter): String? {
        BookHelp.getContent(book, chapter)?.let { return it }
        if (book.isLocal) return null
        val source = appDb.bookSourceDao.getBookSource(book.origin)
            ?: throw ReaderWebException(502, "未找到对应书源")
        return try {
            WebBook.getContentAwait(source, book, chapter)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw ReaderWebException(502, "获取正文失败：${e.localizedMessage}")
        }
    }

    fun aloudResponse(): ReaderWebAloudResponse {
        val aloud = ReaderWebState.currentAloud() ?: return ReaderWebAloudResponse(active = false)
        return ReaderWebAloudResponse(
            active = true,
            bookUrl = aloud.bookUrl,
            chapterIndex = aloud.chapterIndex,
            chapterStart = aloud.chapterStart,
            playing = aloud.playing,
        )
    }

    /**
     * Web 端控制手机朗读：暂停/继续/上一句/下一句/上一章/下一章/停止/从本页开始（fromHere/start）。
     * 除 fromHere/start 外只控制已在运行的朗读（未运行返回 409，需在手机阅读页开始朗读）；stop 幂等，未运行时清理残留高亮。
     */
    suspend fun controlAloud(request: ReaderWebAloudControlRequest): ReaderWebAloudResponse {
        val normalized = normalizeAloudControlAction(request.action)
            ?: throw ReaderWebException(400, "unknown action")
        if (normalized == "fromHere" || normalized == "start") {
            return readAloudFromHere(request.bookUrl, request.chapterIndex, request.chapterStart)
        }
        if (normalized == "stop") {
            if (BaseReadAloudService.isRun) {
                ReadAloud.stop(appCtx)
            }
            // 停止指令异步下发，立即清理内存高亮状态，保证本次响应即为已停止
            ReaderWebState.clearAloud()
            return aloudResponse()
        }
        if (!BaseReadAloudService.isRun) {
            throw ReaderWebException(409, "手机未在朗读")
        }
        when (normalized) {
            "pause" -> ReadAloud.pause(appCtx)
            "resume" -> ReadAloud.resume(appCtx)
            "toggle" -> if (BaseReadAloudService.pause) {
                ReadAloud.resume(appCtx)
            } else {
                ReadAloud.pause(appCtx)
            }

            "prev" -> ReadAloud.prevParagraph(appCtx)
            "next" -> ReadAloud.nextParagraph(appCtx)
            "prevChapter" -> ReadAloud.prevChapter(appCtx)
            "nextChapter" -> ReadAloud.nextChapter(appCtx)
        }
        return aloudResponse()
    }

    /**
     * 从网页当前页开始朗读（对齐手机阅读页点「朗读」/「从本页听」）：
     * 把手机切到网页的书籍、章节与段首，等目标章节排版完成后让手机 TTS 从该处开始并恢复跟随。
     * 手机没打开这本书时直接切书（同媒体键无界面启动朗读）；手机正在朗读别的书时先停掉旧朗读。
     */
    private suspend fun readAloudFromHere(
        bookUrl: String?,
        chapterIndex: Int?,
        chapterStart: Int?,
    ): ReaderWebAloudResponse {
        val targetBookUrl = bookUrl?.takeIf { it.isNotBlank() }
            ?: throw ReaderWebException(400, "bookUrl required")
        val index = chapterIndex ?: throw ReaderWebException(400, "chapterIndex required")
        if (index < 0) throw ReaderWebException(400, "chapterIndex invalid")
        val pos = (chapterStart ?: 0).coerceAtLeast(0)
        val book = appDb.bookDao.getBook(targetBookUrl)
            ?: throw ReaderWebException(404, "书籍不存在")
        if (!book.isType(BookType.text) || book.isAudio || book.isImage || book.isPdf) {
            throw ReaderWebException(400, "仅支持文字书")
        }
        val chapterCount = appDb.bookChapterDao.getChapterCount(targetBookUrl)
        if (chapterCount > 0 && index >= chapterCount) {
            throw ReaderWebException(400, "chapterIndex out of range")
        }
        // 正在朗读别的书：先停掉旧朗读，避免旧服务状态串到新书
        if (BaseReadAloudService.isRun) {
            val runningUrl = BaseReadAloudService.currentSpeechBookUrl
            if (runningUrl != null && runningUrl != targetBookUrl) {
                ReadAloud.stop(appCtx)
                val stopDeadline = SystemClock.elapsedRealtime() + 2000
                while (
                    (BaseReadAloudService.isRun || BaseReadAloudService.currentSpeechBookUrl != null) &&
                    SystemClock.elapsedRealtime() < stopDeadline
                ) {
                    delay(50)
                }
                ReaderWebState.clearAloud()
            }
        }
        // 只有仍在朗读目标书时才复用现有服务；旧书朗读未停完也按当前书重建引擎类型
        val reuseRunning = BaseReadAloudService.isRun &&
            BaseReadAloudService.currentSpeechBookUrl == targetBookUrl
        if (ReadBook.book?.bookUrl != targetBookUrl) {
            // 手机阅读器未打开这本书：直接切换当前书（与媒体键无界面启动朗读同一路径）
            withContext(Dispatchers.IO) {
                ReadBook.resetData(book)
                ReadBook.clearTextChapter()
            }
            withContext(Dispatchers.Main) {
                // resetData 只改 ReadBook 内部状态：补齐阅读页依赖的漫画/书架标记，并同步前台阅读页的 Intent，
                // 避免之后 onNewIntent/重建仍按旧书初始化（正文与菜单由 resetData 回调刷新）
                ReadBook.upReadBookConfig(book)
                ReadBook.inBookshelf = !book.isNotShelf
                (LifecycleHelp.getTopActivity() as? ReadBookActivity)?.let { activity ->
                    activity.intent.putExtra("bookUrl", targetBookUrl)
                    activity.intent.putExtra("index", index)
                    activity.intent.putExtra("chapterPos", pos)
                    activity.intent.putExtra("inBookshelf", ReadBook.inBookshelf)
                }
                ReadBook.openChapter(index, pos, upContent = true)
            }
        } else {
            withContext(Dispatchers.Main) {
                val sameChapter = ReadBook.durChapterIndex == index &&
                    ReadBook.curTextChapter?.let { it.isCompleted && it.chapter.index == index } == true
                if (sameChapter) {
                    if (ReadBook.durChapterPos != pos) {
                        ReadBook.durChapterPos = pos
                        ReadBook.saveRead()
                    }
                } else {
                    ReadBook.openChapter(index, pos, upContent = true)
                }
            }
        }
        // 章节可能走异步取文/下载，等排版完成后再定位朗读
        val deadline = SystemClock.elapsedRealtime() + 12000
        while (true) {
            val ready = withContext(Dispatchers.Main) {
                val textChapter = ReadBook.curTextChapter
                ReadBook.durChapterIndex == index && textChapter != null &&
                    textChapter.isCompleted && textChapter.chapter.index == index
            }
            if (ready) break
            if (SystemClock.elapsedRealtime() > deadline) {
                throw ReaderWebException(502, "章节加载超时")
            }
            delay(120)
        }
        withContext(Dispatchers.Main) {
            val textChapter = ReadBook.curTextChapter
                ?: throw ReaderWebException(502, "章节正文未就绪")
            if (!reuseRunning) {
                // 按当前书选择的 TTS 引擎重建朗读服务类型（同媒体键无界面启动朗读）
                ReadAloud.upReadAloudClass()
            }
            val safePos = pos.coerceAtMost((textChapter.lastReadLength - 1).coerceAtLeast(0))
            val pageIndex = textChapter.getPageIndexByCharIndex(safePos).coerceAtLeast(0)
            val startPos = (safePos - textChapter.getReadLength(pageIndex)).coerceAtLeast(0)
            ReadAloud.play(appCtx, play = true, pageIndex = pageIndex, startPos = startPos)
        }
        // 朗读服务异步启动：短等其接手目标书，并先写入起始位置，避免本次响应仍为 active=false
        val startDeadline = SystemClock.elapsedRealtime() + 2000
        while (
            SystemClock.elapsedRealtime() < startDeadline &&
            !(BaseReadAloudService.isRun &&
                BaseReadAloudService.currentSpeechBookUrl == targetBookUrl)
        ) {
            delay(50)
        }
        if (BaseReadAloudService.isRun &&
            BaseReadAloudService.currentSpeechBookUrl == targetBookUrl
        ) {
            ReaderWebState.updateAloud(targetBookUrl, index, pos)
            ReaderWebState.setAloudPlaying(true)
        }
        return aloudResponse()
    }

    fun marksResponse(bookUrl: String): ReaderWebMarksResponse =
        ReaderWebMarksResponse(ReaderWebMarksStore.get(bookUrl))

    /**
     * 手机端当前阅读配色，供网页对齐「现在在用」的颜色。
     * 背景为纯色时取当前样式的颜色；为图片时取手机端算出的背景平均色（尚未算过则为空）；
     * 文字与强调色取当前日夜/墨水模式下的生效值。
     */
    fun styleResponse(): ReaderWebStyleResponse {
        val config = ReadBookConfig.durConfig
        val bg = if (config.curBgType() == 0) {
            normalizeWebHexColor(config.curBgStr())
        } else {
            webMeanHexColor(ReadBookConfig.bgMeanColor)
        }
        return ReaderWebStyleResponse(
            bg = bg,
            fg = ReadBookConfig.textColor.toWebHexColor(),
            accent = ReadBookConfig.textAccentColor.toWebHexColor(),
        )
    }

    private fun Int.toWebHexColor(): String =
        "#" + (this and 0xFFFFFF).toString(16).padStart(6, '0')

    suspend fun getProgress(bookUrl: String): ReaderWebProgressResponse {
        val book = appDb.bookDao.getBook(bookUrl)
            ?: throw ReaderWebException(404, "书籍不存在")
        return ReaderWebProgressResponse(
            ReaderWebProgress(
                bookUrl = book.bookUrl,
                durChapterIndex = book.durChapterIndex,
                durChapterPos = book.durChapterPos,
                durChapterTitle = book.durChapterTitle,
                durChapterTime = book.durChapterTime,
            )
        )
    }

    suspend fun saveProgress(request: ReaderWebProgressRequest): ReaderWebProgressResponse {
        val bookUrl = request.bookUrl?.takeIf { it.isNotBlank() }
            ?: throw ReaderWebException(400, "bookUrl required")
        val book = appDb.bookDao.getBook(bookUrl)
            ?: throw ReaderWebException(404, "书籍不存在")
        val chapterIndex = request.durChapterIndex
            ?: throw ReaderWebException(400, "durChapterIndex required")
        if (chapterIndex < 0) {
            throw ReaderWebException(400, "durChapterIndex invalid")
        }
        val chapterCount = appDb.bookChapterDao.getChapterCount(bookUrl)
        if (chapterCount > 0 && chapterIndex >= chapterCount) {
            throw ReaderWebException(400, "durChapterIndex out of range")
        }
        val chapterPos = (request.durChapterPos ?: 0).coerceAtLeast(0)
        val chapterTitleForMark = request.durChapterTitle?.takeIf { it.isNotBlank() }
            ?: appDb.bookChapterDao.getChapter(bookUrl, chapterIndex)?.title
        val now = System.currentTimeMillis()
        // 电脑端自主读到的位置单独记忆，供与手机端互相跳转；同步/排版引起的回写不覆盖
        if (!request.fromSync) {
            ReaderWebMarksStore.recordWeb(
                bookUrl,
                ReaderWebMark(chapterIndex, chapterPos, chapterTitleForMark, now),
            )
        }
        if (request.markOnly) {
            return ReaderWebProgressResponse(
                ReaderWebProgress(
                    bookUrl = book.bookUrl,
                    durChapterIndex = book.durChapterIndex,
                    durChapterPos = book.durChapterPos,
                    durChapterTitle = book.durChapterTitle,
                    durChapterTime = book.durChapterTime,
                )
            )
        }
        // 按「读得更多」合并：仅当电脑进度更靠前才回写手机；否则保留手机进度并回传给电脑对齐
        val webAhead = shouldWriteWebProgress(
            request.force, chapterIndex, chapterPos,
            book.durChapterIndex, book.durChapterPos,
        )
        if (webAhead) {
            book.durChapterIndex = chapterIndex
            book.durChapterPos = chapterPos
            book.durChapterTitle = chapterTitleForMark
            book.durChapterTime = now
            book.update()
            // 手机停在同一本书的阅读页时即时同步，避免前台旧位置回写覆盖
            ReadBook.book?.takeIf { it.bookUrl == bookUrl }?.let {
                val progress = BookProgress(book)
                ReadBook.webBookProgress = progress
                postEvent(EventBus.WEB_PROGRESS_SYNC, progress)
            }
            // 电脑端读到的位置也触发手机预下载前后章节，避免只有手机阅读页打开时才有预下载
            ReaderWebPreloader.ensureAround(book, chapterIndex)
        }
        return ReaderWebProgressResponse(
            ReaderWebProgress(
                bookUrl = bookUrl,
                durChapterIndex = book.durChapterIndex,
                durChapterPos = book.durChapterPos,
                durChapterTitle = book.durChapterTitle,
                durChapterTime = book.durChapterTime,
            )
        )
    }
    private val webPrefsLock = Any()

    private fun webPrefsStore() =
        appCtx.getSharedPreferences(WEB_PREFS_FILE, 0)

    fun prefsResponse(): ReaderWebPrefsResponse = synchronized(webPrefsLock) {
        val store = webPrefsStore()
        val updatedAt = store.getLong(KEY_WEB_PREFS_TIME, 0L)
        val json = store.getString(KEY_WEB_PREFS_JSON, null)
        if (updatedAt <= 0L || json.isNullOrBlank()) return ReaderWebPrefsResponse()
        val prefs = GSON.fromJsonObject<ReaderWebPrefs>(json).getOrNull()
        ReaderWebPrefsResponse(updatedAt, prefs)
    }

    fun savePrefs(request: ReaderWebPrefs): ReaderWebPrefsResponse = synchronized(webPrefsLock) {
        val store = webPrefsStore()
        val prevTime = store.getLong(KEY_WEB_PREFS_TIME, 0L)
        val updatedAt = maxOf(System.currentTimeMillis(), prevTime + 1)
        val normalized = normalizeWebPrefs(request)
        store.edit()
            .putString(KEY_WEB_PREFS_JSON, GSON.toJson(normalized))
            .putLong(KEY_WEB_PREFS_TIME, updatedAt)
            .apply()
        ReaderWebPrefsResponse(updatedAt, normalized)
    }

    // ---------- 替换规则（Web 端与扩展共用，落库到手机端 replace_rules） ----------

    fun replaceRulesResponse(): ReaderWebReplaceRulesResponse =
        ReaderWebReplaceRulesResponse(
            rules = appDb.replaceRuleDao.all.map(::toWebReplaceRule),
            bookReplace = currentBookReplaceState(),
        )

    private fun currentBookReplaceState(): ReaderWebBookReplaceState? =
        ReadBook.book?.let { book ->
            ReaderWebBookReplaceState(
                useReplaceRule = book.getUseReplaceRule(),
                manualReplaceRuleEnabled = book.config.manualReplaceRuleEnabled,
                selectedRuleIds = book.config.manualReplaceRuleIds,
            )
        }

    suspend fun setBookReplaceMode(
        request: ReaderWebBookReplaceModeRequest,
    ): ReaderWebReplaceRulesResponse {
        val book = ReadBook.book ?: throw ReaderWebException(404, "当前未打开书籍")
        val mode = resolveBookReplaceMode(
            currentUseReplaceRule = book.getUseReplaceRule(),
            currentManualReplaceRuleEnabled = book.config.manualReplaceRuleEnabled,
            currentSelectedRuleIds = book.config.manualReplaceRuleIds,
            request = request,
        )
        book.setUseReplaceRule(mode.useReplaceRule)
        book.config.manualReplaceRuleEnabled = mode.manualReplaceRuleEnabled
        book.config.manualReplaceRuleIds = mode.selectedRuleIds
        ReadBook.saveRead()
        refreshAfterReplaceRuleChange()
        return replaceRulesResponse()
    }

    /**
     * 新增或修改替换规则：
     * - 匹配内容必填；正则模式校验语法（含尾随 `|` 的已知超时写法）
     * - 新建规则默认只作用于正文（scopeContent=true）、启用、排到末尾
     * - 修改只覆盖 Web 端可编辑字段，分组/作用范围勾选/超时等沿用原规则
     * - 变更后刷新内存规则并让手机阅读页重载当前章节，Web 端随后清缓存重载
     */
    suspend fun saveReplaceRule(request: ReaderWebReplaceRuleRequest): ReaderWebReplaceRulesResponse {
        val pattern = request.pattern?.trim().orEmpty()
        if (pattern.isEmpty()) throw ReaderWebException(400, "匹配内容不能为空")
        if (pattern.length > MAX_RULE_PATTERN) throw ReaderWebException(400, "匹配内容过长")
        val id = request.id ?: 0L
        val existing = if (id > 0) {
            appDb.replaceRuleDao.findById(id) ?: throw ReaderWebException(404, "规则不存在")
        } else null
        val isRegex = request.isRegex ?: existing?.isRegex ?: false
        val replacement = request.replacement ?: existing?.replacement.orEmpty()
        // 与预览/AI 同口径：Web 端不允许写入 @js: 替换（App 内替换引擎会执行任意脚本）
        if (replacement.startsWith("@js:", ignoreCase = true)) {
            throw ReaderWebException(400, "不支持 JS 替换")
        }
        if (replacement.length > MAX_RULE_REPLACEMENT) throw ReaderWebException(400, "替换内容过长")
        if (isRegex) {
            val compiled = try {
                Pattern.compile(pattern)
            } catch (_: PatternSyntaxException) {
                throw ReaderWebException(400, "正则表达式无效")
            }
            if (pattern.endsWith('|') && !pattern.endsWith("\\|")) {
                throw ReaderWebException(400, "正则表达式无效")
            }
            // 保存前用有界隔离执行器试跑当前章片段：超时/替换写法错误直接 400，
            // 避免保存后重载当前章走 App 内普通替换（3 秒超时重启）
            val sample = replaceRuleTrialSample()
            if (sample.isNotEmpty()) {
                try {
                    runRegexWithTimeout(PREVIEW_TIMEOUT_MS, "匹配超时，请简化正则") {
                        compiled.matcher(sample).replaceAll(replacement)
                    }
                } catch (_: IndexOutOfBoundsException) {
                    throw ReaderWebException(400, "替换内容中的 $ 或 \\ 写法无效")
                } catch (_: IllegalArgumentException) {
                    throw ReaderWebException(400, "替换内容中的 $ 或 \\ 写法无效")
                }
            }
        }
        val scope = request.scope?.trim()?.takeIf { it.isNotEmpty() }
        val bookUrl = request.bookUrl?.trim()?.takeIf { it.isNotEmpty() }
        val name = request.name?.trim()?.takeIf { it.isNotEmpty() }
            ?: existing?.name?.takeIf { it.isNotBlank() }
            ?: deriveReplaceRuleName(pattern)
        if (existing != null) {
            appDb.replaceRuleDao.update(
                existing.copy(
                    name = name,
                    pattern = pattern,
                    replacement = replacement,
                    isRegex = isRegex,
                    isEnabled = request.isEnabled ?: existing.isEnabled,
                    scope = scope,
                    bookUrl = bookUrl,
                )
            )
        } else {
            val rule = ReplaceRule(
                name = name,
                pattern = pattern,
                replacement = replacement,
                isRegex = isRegex,
                isEnabled = request.isEnabled ?: true,
                scope = scope,
                bookUrl = bookUrl,
                scopeContent = true,
                order = appDb.replaceRuleDao.maxOrder + 1,
            )
            appDb.replaceRuleDao.insert(rule).firstOrNull()?.let { rowId ->
                rule.id = rowId
                // 手动替换模式下新建的规则自动纳入当前书勾选列表，避免加了规则却不生效
                ReadBook.book?.takeIf { it.config.manualReplaceRuleEnabled }?.let { book ->
                    book.config.manualReplaceRuleIds = book.config.manualReplaceRuleIds + rowId
                    ReadBook.saveRead()
                }
            }
        }
        refreshAfterReplaceRuleChange()
        return replaceRulesResponse()
    }

    suspend fun deleteReplaceRule(request: ReaderWebReplaceRuleIdRequest): ReaderWebReplaceRulesResponse {
        val id = request.id ?: throw ReaderWebException(400, "id required")
        val existing = appDb.replaceRuleDao.findById(id)
            ?: throw ReaderWebException(404, "规则不存在")
        // 内置规则删除后记入黑名单，避免以后提升 replaceRuleVersion 时被重新导回
        DefaultData.markReplaceRuleRemoved(listOf(existing.id))
        appDb.replaceRuleDao.delete(existing)
        ReplacePreviewConfig.removeSample(existing.id)
        refreshAfterReplaceRuleChange()
        return replaceRulesResponse()
    }

    private fun toWebReplaceRule(rule: ReplaceRule): ReaderWebReplaceRuleItem =
        ReaderWebReplaceRuleItem(
            id = rule.id,
            name = rule.name,
            pattern = rule.pattern,
            replacement = rule.replacement,
            isRegex = rule.isRegex,
            isEnabled = rule.isEnabled,
            scope = rule.scope,
            bookUrl = rule.bookUrl,
            scopeContent = rule.scopeContent,
            scopeTitle = rule.scopeTitle,
            scopeSource = rule.scopeSource,
        )

    /** 未填名称时取匹配内容首行前 24 字作规则名 */
    private fun deriveReplaceRuleName(pattern: String): String {
        val firstLine = pattern.lineSequence().firstOrNull()?.trim().orEmpty()
        return firstLine.take(24).ifBlank { "替换规则" }
    }

    /** 保存正则规则前的试跑样本：当前打开章节的正文片段（≤ 预览上限）；未打开书时返回空串跳过试跑 */
    private fun replaceRuleTrialSample(): String {
        val chapter = ReadBook.curTextChapter ?: return ""
        val text = chapter.pages.asSequence()
            .take(4)
            .joinToString(separator = "") { it.text }
        return text.take(MAX_PREVIEW_SAMPLE)
    }

    /** 规则变更后刷新 ContentProcessor 缓存，并让手机阅读页重载当前章节（与 App 内改规则一致） */
    private suspend fun refreshAfterReplaceRuleChange() {
        withContext(Dispatchers.IO) {
            val book = ReadBook.book
            if (book != null) {
                ContentProcessor.get(book.name, book.origin).upReplaceRules()
                ReadBook.clearTextChapter()
                ReadBook.loadContent(resetPageOffset = false)
            } else {
                ContentProcessor.upReplaceRules()
            }
        }
    }

    // ---------- 当前书全文搜索（Web 端） ----------

    /**
     * 搜索当前书已缓存章节：与 /api/content 走同一条正文处理链（含手动替换/繁简），
     * 命中的 offset 与 Web 端正文偏移口径一致；未缓存章节跳过，不联网抓取。
     *
     * 支持分批：传 [count] > 0 时只处理 [start] 起最多 count 章（上限 [MAX_SEARCH_BATCH_CHAPTERS]），
     * 单批处理超过 [SEARCH_BATCH_BUDGET_MS] 也会提前返回未处理的 nextStart，由调用方续拉；
     * 不传 [count] 则一次搜完（兼容旧调用）。[maxMatches] 为本批最多返回命中数。
     */
    suspend fun search(
        bookUrl: String,
        query: String,
        regex: Boolean,
        start: Int = 0,
        count: Int = 0,
        maxMatches: Int? = null,
    ): ReaderWebSearchResponse {
        val q = query.trim()
        if (q.isEmpty()) throw ReaderWebException(400, "搜索内容不能为空")
        if (q.length > MAX_SEARCH_QUERY) throw ReaderWebException(400, "搜索内容过长")
        val book = appDb.bookDao.getBook(bookUrl)
            ?: throw ReaderWebException(404, "书籍不存在")
        if (book.isPdf) throw ReaderWebException(400, "暂不支持 PDF")
        if (appDb.bookChapterDao.getChapterList(bookUrl).isEmpty()) {
            refreshToc(book)
        }
        val chapters = appDb.bookChapterDao.getChapterList(bookUrl)
        val total = chapters.size
        if (start < 0) throw ReaderWebException(400, "start 无效")
        if (start >= total) {
            return ReaderWebSearchResponse(
                bookUrl = bookUrl,
                query = q,
                regex = regex,
                totalChapters = total,
                searchedChapters = 0,
                skippedChapters = 0,
                matches = emptyList(),
                truncated = false,
                nextStart = total,
                done = true,
            )
        }
        val batched = count > 0
        val endIndex = if (batched) {
            (start + count.coerceAtMost(MAX_SEARCH_BATCH_CHAPTERS)).coerceAtMost(total)
        } else {
            total
        }
        val limit = (maxMatches ?: MAX_SEARCH_MATCHES).coerceIn(1, MAX_SEARCH_MATCHES)
        val pattern = try {
            Pattern.compile(q, if (regex) 0 else Pattern.LITERAL)
        } catch (_: PatternSyntaxException) {
            throw ReaderWebException(400, "正则表达式无效")
        }
        return searchMutex.withLock {
            // 用户正则统一走有界执行：Java 正则回溯无法可靠中断，超时直接返回 400
            // 预算只统计正则匹配耗时，不把章节读取/正文处理的 IO 时间算进来
            var regexBudgetMs = SEARCH_REGEX_BUDGET_MS
            val matches = ArrayList<ReaderWebSearchMatch>()
            var searched = 0
            var skipped = 0
            var truncated = false
            val batchStartNanos = System.nanoTime()
            var pos = start
            while (pos < endIndex) {
                currentCoroutineContext().ensureActive()
                // 分批模式下单批超时即切段返回，剩余章节由前端续拉，保持每次请求短小
                if (batched && pos > start &&
                    (System.nanoTime() - batchStartNanos) / 1_000_000L >= SEARCH_BATCH_BUDGET_MS
                ) {
                    break
                }
                val chapter = chapters[pos]
                val raw = BookHelp.getContent(book, chapter)
                if (raw == null) {
                    skipped++
                    pos++
                    continue
                }
                searched++
                val (title, bookContent) = ReadBook.processChapterContent(book, chapter, raw)
                val content = bookContent.toString()
                val chapterTitle = title.ifBlank { chapter.title }
                val chapterMaxMatches = limit - matches.size
                val (ranges, hitLimit) = if (regex) {
                    if (regexBudgetMs <= 0) throw ReaderWebException(400, "搜索超时，请简化正则")
                    val startedAt = System.nanoTime()
                    val result = runRegexWithTimeout(
                        regexBudgetMs.coerceAtMost(SEARCH_REGEX_STEP_TIMEOUT_MS),
                        "搜索超时，请简化正则",
                    ) {
                        findSearchRanges(pattern, content, chapterMaxMatches)
                    }
                    regexBudgetMs -= ((System.nanoTime() - startedAt) / 1_000_000L).coerceAtLeast(0L)
                    result
                } else {
                    findSearchRanges(pattern, content, chapterMaxMatches)
                }
                for (range in ranges) {
                    val matchStart = range.first
                    val matchEnd = range.last + 1
                    val snippetStart = (matchStart - SNIPPET_RADIUS).coerceAtLeast(0)
                    val snippetEnd = (matchEnd + SNIPPET_RADIUS).coerceAtMost(content.length)
                    matches.add(
                        ReaderWebSearchMatch(
                            index = chapter.index,
                            chapterTitle = chapterTitle,
                            offset = matchStart,
                            length = matchEnd - matchStart,
                            snippet = content.substring(snippetStart, snippetEnd),
                            snippetOffset = matchStart - snippetStart,
                        )
                    )
                }
                pos++
                if (hitLimit || matches.size >= limit) {
                    truncated = true
                    break
                }
                // 让出线程，避免连续处理章节时堵住其它 IO 任务
                yield()
            }
            val nextStart = pos
            val done = truncated || nextStart >= total
            ReaderWebSearchResponse(
                bookUrl = bookUrl,
                query = q,
                regex = regex,
                totalChapters = total,
                searchedChapters = searched,
                skippedChapters = skipped,
                matches = matches,
                truncated = truncated,
                nextStart = if (done) total else nextStart,
                done = done,
            )
        }
    }

    private fun findSearchRanges(
        pattern: Pattern,
        content: String,
        max: Int,
    ): Pair<List<IntRange>, Boolean> {
        if (max <= 0) return emptyList<IntRange>() to true
        val matcher = pattern.matcher(content)
        val ranges = ArrayList<IntRange>()
        var truncated = false
        while (matcher.find()) {
            val start = matcher.start()
            val end = matcher.end()
            if (end <= start) continue
            if (ranges.size >= max) {
                truncated = true
                break
            }
            ranges.add(start until end)
        }
        return ranges to truncated
    }

    // ---------- 替换规则样本预览（真实 Java 正则引擎，带超时） ----------

    fun replaceRulePreview(request: ReaderWebReplacePreviewRequest): ReaderWebReplacePreviewResponse {
        val pattern = request.pattern?.trim().orEmpty()
        if (pattern.isEmpty()) throw ReaderWebException(400, "匹配内容不能为空")
        if (pattern.length > MAX_RULE_PATTERN) throw ReaderWebException(400, "匹配内容过长")
        val replacement = request.replacement.orEmpty()
        if (replacement.startsWith("@js:", ignoreCase = true)) {
            throw ReaderWebException(400, "不支持 JS 替换")
        }
        if (replacement.length > MAX_RULE_REPLACEMENT) throw ReaderWebException(400, "替换内容过长")
        val isRegex = request.isRegex ?: true
        val sample = request.sample.orEmpty().take(MAX_PREVIEW_SAMPLE)
        val after = if (isRegex) {
            val compiled = try {
                Pattern.compile(pattern)
            } catch (_: PatternSyntaxException) {
                throw ReaderWebException(400, "正则表达式无效")
            }
            try {
                runRegexWithTimeout(PREVIEW_TIMEOUT_MS, "匹配超时，请简化正则") {
                    compiled.matcher(sample).replaceAll(replacement)
                }
            } catch (_: IndexOutOfBoundsException) {
                throw ReaderWebException(400, "替换内容中的 $ 或 \\ 写法无效")
            } catch (_: IllegalArgumentException) {
                throw ReaderWebException(400, "替换内容中的 $ 或 \\ 写法无效")
            }
        } else {
            sample.replace(pattern, replacement)
        }
        return ReaderWebReplacePreviewResponse(
            matched = after != sample,
            before = sample,
            after = after,
        )
    }

    // ---------- AI 写规则：接口配置（key 存手机本机）与生成 ----------

    private val aiPrefsLock = Any()

    private fun aiPrefsStore() = appCtx.getSharedPreferences(AI_PREFS_FILE, 0)

    fun aiConfigResponse(): ReaderWebAiConfigResponse = synchronized(aiPrefsLock) {
        val store = aiPrefsStore()
        val baseUrl = store.getString(KEY_AI_BASE_URL, "").orEmpty()
        val model = store.getString(KEY_AI_MODEL, "").orEmpty()
        val key = store.getString(KEY_AI_API_KEY, "").orEmpty()
        ReaderWebAiConfigResponse(
            baseUrl = baseUrl,
            model = model,
            hasKey = key.isNotEmpty(),
            keyHint = when {
                key.length > 4 -> "…" + key.takeLast(4)
                key.isNotEmpty() -> "…" + key.takeLast(1)
                else -> ""
            },
        )
    }

    fun saveAiConfig(request: ReaderWebAiConfig): ReaderWebAiConfigResponse = synchronized(aiPrefsLock) {
        val store = aiPrefsStore()
        val editor = store.edit()
        val prevBaseUrl = store.getString(KEY_AI_BASE_URL, "").orEmpty()
        val nextBaseUrl = request.baseUrl?.let { raw ->
            val url = raw.trim().trimEnd('/')
            if (url.isNotEmpty()) {
                if (!url.startsWith("http://") && !url.startsWith("https://")) {
                    throw ReaderWebException(400, "接口地址需以 http:// 或 https:// 开头")
                }
                if (url.length > MAX_AI_BASE_URL) throw ReaderWebException(400, "接口地址过长")
            }
            url
        }
        nextBaseUrl?.let { editor.putString(KEY_AI_BASE_URL, it) }
        request.model?.let { editor.putString(KEY_AI_MODEL, it.trim().take(MAX_AI_MODEL)) }
        val key = request.apiKey?.trim().orEmpty()
        val baseChanged = nextBaseUrl != null && nextBaseUrl != prevBaseUrl
        when {
            request.clearKey == true -> editor.remove(KEY_AI_API_KEY)
            key.isNotEmpty() -> editor.putString(KEY_AI_API_KEY, key.take(MAX_AI_KEY))
            // 接口地址变更且未重新输入 Key：清掉旧 Key，避免已存 Key 被发往新地址
            baseChanged -> editor.remove(KEY_AI_API_KEY)
        }
        editor.apply()
        aiConfigResponse()
    }

    /**
     * 调 OpenAI 兼容的 /chat/completions 生成替换规则：
     * 只发送用户描述与样本片段（≤800 字），不发送整章正文；返回前校验正则与替换文本，禁止 @js:。
     */
    suspend fun aiGenerateRule(request: ReaderWebAiRuleRequest): ReaderWebAiRuleResponse {
        val description = request.description?.trim().orEmpty()
        if (description.isEmpty()) throw ReaderWebException(400, "请填写描述")
        if (description.length > MAX_AI_DESC) throw ReaderWebException(400, "描述过长")
        val sample = request.sample?.trim().orEmpty().take(MAX_AI_SAMPLE)
        val config = aiConfigResponse()
        if (config.baseUrl.isBlank()) throw ReaderWebException(400, "未配置 AI 接口地址")
        if (config.model.isBlank()) throw ReaderWebException(400, "未配置模型")
        val apiKey = synchronized(aiPrefsLock) {
            aiPrefsStore().getString(KEY_AI_API_KEY, "").orEmpty()
        }
        val messages = buildAiRuleMessages(description, sample, request.bookName?.trim().orEmpty())
        val content = requestAiCompletion(config.baseUrl, config.model, apiKey, messages)
        return parseAiRuleContent(content)
    }

    private fun buildAiRuleMessages(
        description: String,
        sample: String,
        bookName: String,
    ): List<Map<String, String>> {
        val system = """
            你是 Legado 阅读器的替换规则助手。根据用户的描述和样本，生成一条清理正文噪声的替换规则。
            只输出一个 JSON 对象，不要输出解释或 Markdown 代码块，字段如下：
            {"name":"规则中文名","pattern":"Java 正则表达式","replacement":"替换文本，删除时为空字符串","isRegex":true}
            要求：
            1. 只允许纯正则，replacement 禁止以 @js: 开头。
            2. 只匹配要删除/替换的噪声本身，不能误删正常正文；整行匹配用 (?m) 与 ^...$，必要时用 \n? 吃掉换行。
            3. 无法生成时输出 {"error":"原因"}。
        """.trimIndent()
        val user = buildString {
            if (bookName.isNotBlank()) appendLine("书名：$bookName")
            appendLine("描述：$description")
            if (sample.isNotBlank()) {
                appendLine("样本：")
                append(sample)
            }
        }.trim()
        return listOf(
            mapOf("role" to "system", "content" to system),
            mapOf("role" to "user", "content" to user),
        )
    }

    private suspend fun requestAiCompletion(
        baseUrl: String,
        model: String,
        apiKey: String,
        messages: List<Map<String, String>>,
    ): String = withContext(Dispatchers.IO) {
        val url = if (baseUrl.endsWith("/chat/completions")) {
            baseUrl
        } else {
            "$baseUrl/chat/completions"
        }
        val payload = mapOf(
            "model" to model,
            "messages" to messages,
            "temperature" to 0.2,
            "stream" to false,
        )
        val requestBuilder = Request.Builder()
            .url(url)
            .post(GSON.toJson(payload).toRequestBody("application/json; charset=utf-8".toMediaType()))
        if (apiKey.isNotEmpty()) {
            requestBuilder.header("Authorization", "Bearer $apiKey")
        }
        val response = try {
            aiHttpClient.newCall(requestBuilder.build()).execute()
        } catch (e: Exception) {
            throw ReaderWebException(502, "AI 请求失败：${e.localizedMessage ?: e.javaClass.simpleName}")
        }
        response.use { resp ->
            val text = resp.body.string()
            if (!resp.isSuccessful) {
                val brief = text.take(300)
                throw ReaderWebException(502, "AI 接口返回 ${resp.code}${if (brief.isNotBlank()) "：$brief" else ""}")
            }
            val root = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull()
            val content = runCatching {
                root?.getAsJsonArray("choices")?.firstOrNull()?.asJsonObject
                    ?.getAsJsonObject("message")?.get("content")
                    ?.takeUnless { it.isJsonNull }
                    ?.asString
            }.getOrNull()
            if (content.isNullOrBlank()) throw ReaderWebException(502, "AI 返回内容为空")
            content
        }
    }

    private fun parseAiRuleContent(content: String): ReaderWebAiRuleResponse {
        val jsonText = extractJsonObject(content)
            ?: throw ReaderWebException(502, "AI 返回内容无法解析")
        val obj = runCatching { JsonParser.parseString(jsonText).asJsonObject }.getOrNull()
            ?: throw ReaderWebException(502, "AI 返回内容无法解析")
        val err = obj.strValue("error")
        if (err.isNotBlank()) throw ReaderWebException(400, "AI 无法生成规则：$err")
        val pattern = obj.strValue("pattern").trim()
        if (pattern.isEmpty()) throw ReaderWebException(400, "AI 未返回匹配内容")
        if (pattern.length > MAX_RULE_PATTERN) throw ReaderWebException(400, "AI 生成的匹配内容过长")
        val replacement = obj.strValue("replacement")
        if (replacement.length > MAX_RULE_REPLACEMENT) throw ReaderWebException(400, "AI 生成的替换内容过长")
        if (replacement.startsWith("@js:", ignoreCase = true)) {
            throw ReaderWebException(400, "不支持 JS 替换")
        }
        val isRegex = obj.boolValue("isRegex", true)
        if (isRegex) {
            try {
                Pattern.compile(pattern)
            } catch (_: PatternSyntaxException) {
                throw ReaderWebException(400, "AI 生成的正则表达式无效")
            }
            if (pattern.endsWith('|') && !pattern.endsWith("\\|")) {
                throw ReaderWebException(400, "AI 生成的正则表达式无效")
            }
        }
        val name = obj.strValue("name").trim().take(40).ifEmpty { deriveReplaceRuleName(pattern) }
        return ReaderWebAiRuleResponse(
            name = name,
            pattern = pattern,
            replacement = replacement,
            isRegex = isRegex,
        )
    }

    private fun extractJsonObject(content: String): String? {
        val cleaned = content
            .replace(Regex("```[a-zA-Z]*\\s*"), "")
            .replace("```", "")
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return cleaned.substring(start, end + 1)
    }

    private fun JsonObject.strValue(key: String): String {
        val element = get(key) ?: return ""
        if (element.isJsonNull) return ""
        return runCatching { element.asString }.getOrElse { element.toString() }
    }

    private fun JsonObject.boolValue(key: String, default: Boolean): Boolean {
        val element = get(key) ?: return default
        if (element.isJsonNull) return default
        return runCatching { element.asBoolean }.getOrDefault(default)
    }

}
