package io.legado.app.help.readerweb

import io.legado.app.constant.BookType
import io.legado.app.constant.EventBus
import io.legado.app.utils.GSON
import io.legado.app.utils.fromJsonObject
import android.os.SystemClock
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.data.entities.BookProgress
import io.legado.app.help.LifecycleHelp
import io.legado.app.help.book.BookHelp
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import splitties.init.appCtx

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

}
