package io.legado.app.help.readerweb

import io.legado.app.constant.BookType
import io.legado.app.constant.EventBus
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.data.entities.BookProgress
import io.legado.app.help.book.BookHelp
import io.legado.app.help.book.isAudio
import io.legado.app.help.book.isImage
import io.legado.app.help.book.isLocal
import io.legado.app.help.book.isNotShelf
import io.legado.app.help.book.isPdf
import io.legado.app.help.book.isType
import io.legado.app.help.book.update
import io.legado.app.model.ReadBook
import io.legado.app.model.localBook.LocalBook
import io.legado.app.model.webBook.WebBook
import io.legado.app.utils.postEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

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

data class ReaderWebProgressRequest(
    val bookUrl: String? = null,
    val durChapterIndex: Int? = null,
    val durChapterPos: Int? = null,
    val durChapterTitle: String? = null,
    /** 由手机进度同步或排版调整引起的回写，不作为电脑端自主阅读位置记忆 */
    val fromSync: Boolean = false,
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
        return ReaderWebContentResponse(
            bookUrl = bookUrl,
            index = index,
            title = title.ifBlank { chapter.title },
            content = bookContent.toString(),
            totalChapters = total,
        )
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

    fun marksResponse(bookUrl: String): ReaderWebMarksResponse =
        ReaderWebMarksResponse(ReaderWebMarksStore.get(bookUrl))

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
        // 按「读得更多」合并：仅当电脑进度更靠前才回写手机；否则保留手机进度并回传给电脑对齐
        val webAhead = isProgressAhead(
            chapterIndex, chapterPos,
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
}
