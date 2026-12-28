package io.legado.app.help.readerweb

import io.legado.app.constant.AppLog
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.help.book.BookHelp
import io.legado.app.help.book.isAudio
import io.legado.app.help.book.isImage
import io.legado.app.help.book.isLocal
import io.legado.app.help.book.isPdf
import io.legado.app.help.config.AppConfig
import io.legado.app.model.CacheBook
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.ConcurrentHashMap

/**
 * Web看书阅读位置的章节预下载：口径与手机端 ReadBook.preDownload 一致（设置项 preDownloadNum，前后各不超过 5 章），
 * 复用 CacheBook 的下载任务与去重，正文落盘到 BookHelp 缓存，之后 /api/preload 可直接从本地读出发给网页端。
 */
object ReaderWebPreloader {

    /** 网页端单次预取的最大半径（前后各几章），避免一次下发过多正文撑大网页内存。 */
    const val MAX_RADIUS = 5

    /** 失败章节冷却时间：同一章节短时间内不重复请求网络。 */
    private const val FAIL_COOLDOWN_MS = 60_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val semaphore = Semaphore(2)
    private val jobs = ConcurrentHashMap<String, Job>()
    private val centers = ConcurrentHashMap<String, Int>()
    private val failedUntil = ConcurrentHashMap<String, Long>()

    /** 当前设置允许的预下载半径；未开启（<2）返回 0。 */
    fun radius(): Int {
        val n = AppConfig.preDownloadNum
        return if (n < 2) 0 else minOf(n, MAX_RADIUS)
    }

    /**
     * 确保 [book] 当前阅读章节 [index] 前后各 radius() 章已落盘（已在本地或正在下载的跳过）。
     * 非阻塞：后台协程按「先向后、再向前、由近到远」顺序下载；同一本书切换位置时取消旧任务重排。
     */
    fun ensureAround(book: Book, index: Int) {
        if (book.isLocal || book.isPdf || book.isAudio || book.isImage) return
        val radius = radius()
        if (radius <= 0 || index < 0) return
        val count = appDb.bookChapterDao.getChapterCount(book.bookUrl)
        if (count <= 0 || index >= count) return
        val key = book.bookUrl
        val running = jobs[key]
        if (running?.isActive == true && centers[key] == index) return
        running?.cancel()
        centers[key] = index
        val targets = buildList {
            for (d in 1..radius) {
                val next = index + d
                if (next < count) add(next)
            }
            for (d in 1..radius) {
                val prev = index - d
                if (prev >= 0) add(prev)
            }
        }
        val job = scope.launch {
            try {
                val source = appDb.bookSourceDao.getBookSource(book.origin) ?: return@launch
                val now = System.currentTimeMillis()
                for (i in targets) {
                    val failKey = "$key|$i"
                    if ((failedUntil[failKey] ?: 0L) > now) continue
                    val chapter = appDb.bookChapterDao.getChapter(key, i) ?: continue
                    if (chapter.isVolume || BookHelp.hasContent(book, chapter)) continue
                    semaphore.withPermit {
                        try {
                            CacheBook.getOrCreate(source, book).downloadAwait(chapter)
                            failedUntil.remove(failKey)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            failedUntil[failKey] = System.currentTimeMillis() + FAIL_COOLDOWN_MS
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.put("Web看书预下载出错", e)
            }
        }
        jobs[key] = job
        job.invokeOnCompletion {
            jobs.remove(key, job)
            centers.remove(key, index)
        }
    }
}
