package io.legado.app.ui.main.bookshelf

import android.app.Application
import androidx.lifecycle.MutableLiveData
import com.google.gson.JsonObject
import com.google.gson.stream.JsonWriter
import io.legado.app.R
import io.legado.app.base.BaseViewModel
import io.legado.app.constant.AppLog
import io.legado.app.constant.BookType
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.data.entities.BookCollection
import io.legado.app.data.entities.replaceBookAfterSourceChange
import io.legado.app.data.entities.BookSource
import io.legado.app.data.entities.BookSourcePart
import io.legado.app.exception.NoStackTraceException
import io.legado.app.help.book.isLocal
import io.legado.app.help.book.removeType
import io.legado.app.help.book.savePreservingCustomCoverUrl
import io.legado.app.help.book.update
import io.legado.app.help.config.AppConfig
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.help.http.decompressed
import io.legado.app.help.http.newCallResponseBody
import io.legado.app.help.http.okHttpClient
import io.legado.app.help.http.text
import io.legado.app.model.analyzeRule.AnalyzeUrl
import io.legado.app.model.localBook.LocalBook
import io.legado.app.model.SourceCallBack
import io.legado.app.model.webBook.WebBook
import io.legado.app.utils.FileUtils
import io.legado.app.utils.GSON
import io.legado.app.utils.NetworkUtils
import io.legado.app.utils.fromJsonArray
import io.legado.app.utils.fromJsonObject
import io.legado.app.utils.isAbsUrl
import io.legado.app.utils.isJsonArray
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter

class BookshelfViewModel(application: Application) : BaseViewModel(application) {
    val addBookProgressLiveData = MutableLiveData(-1)
    var addBookJob: Coroutine<*>? = null

    fun addBookByUrl(bookUrls: String, groupId: Long) {
        var successCount = 0
        addBookJob = execute {
            val hasBookUrlPattern: List<BookSourcePart> by lazy {
                appDb.bookSourceDao.hasBookUrlPattern
            }
            val urls = bookUrls.split("\n")
            for (url in urls) {
                val bookUrl = url.trim()
                if (bookUrl.isEmpty()) continue
                val existedBook = appDb.bookDao.getBook(bookUrl)
                if (existedBook != null) {
                    val mergedGroup = mergeBookGroupForUrlAdd(existedBook.group, groupId)
                    if (mergedGroup != existedBook.group) {
                        existedBook.group = mergedGroup
                        existedBook.update()
                    }
                    successCount++
                    continue
                }
                val baseUrl = NetworkUtils.getBaseUrl(bookUrl) ?: continue
                var source: BookSource? = null
                val urlMatcher = AnalyzeUrl.paramPattern.matcher(bookUrl)
                if (urlMatcher.find()) { //指定书源
                    val origin = GSON.fromJsonObject<AnalyzeUrl.UrlOption>(
                        bookUrl.substring(urlMatcher.end())
                    ).getOrNull()?.getOrigin()
                    try {
                        origin?.let {
                            appDb.bookSourceDao.getBookSource(it)?.let { bs ->
                                if (bookUrl.matches(bs.bookUrlPattern!!.toRegex())) {
                                    source = bs
                                }
                            }
                        }
                    } catch (_: Exception) {
                    }
                }
                if (source == null) { //根据域名找书源
                    source = appDb.bookSourceDao.getBookSourceAddBook(baseUrl)
                }
                if (source == null) {
                    for (bookSource in hasBookUrlPattern) { //在所有启用的书源中查找
                        try {
                            val bs = bookSource.getBookSource()!!
                            if (bookUrl.matches(bs.bookUrlPattern!!.toRegex())) {
                                source = bs
                                break
                            }
                        } catch (_: Exception) {
                        }
                    }
                }
                val bookSource = source ?: continue
                val book = Book(
                    bookUrl = bookUrl,
                    origin = bookSource.bookSourceUrl,
                    originName = bookSource.bookSourceName
                )
                kotlin.runCatching {
                    WebBook.getBookInfoAwait(bookSource, book)
                }.onSuccess {
                    val dbBook = appDb.bookDao.getBook(it.name, it.author)
                    if (dbBook != null) {
                        val toc = WebBook.getChapterListAwait(bookSource, it).getOrThrow()
                        val migratedBook = migrateBookForUrlAdd(dbBook, it, toc, groupId)
                        replaceBookAfterSourceChange(dbBook, migratedBook, toc, clearActiveReader = false)
                    } else {
                        it.group = mergeBookGroupForUrlAdd(it.group, groupId)
                        it.order = appDb.bookDao.minOrder - 1
                        it.savePreservingCustomCoverUrl()
                    }
                    successCount++
                    addBookProgressLiveData.postValue(successCount)
                }
            }
        }.onSuccess {
            if (successCount > 0) {
                context.toastOnUi(R.string.success)
            } else {
                context.toastOnUi("添加网址失败")
            }
        }.onError {
            AppLog.put("添加网址出错\n${it.localizedMessage}", it, true)
        }.onFinally {
            addBookProgressLiveData.postValue(-1)
        }
    }

    fun toggleTop(book: Book) {
        execute {
            // 单列更新：避免整行回写旧快照覆盖并发落库的进度/目录；也不就地改适配器对象，角标随 Flow 刷新
            appDb.bookDao.updateTop(book.bookUrl, !book.top)
        }
    }

    fun setTop(books: List<Book>, top: Boolean) {
        execute {
            books.forEach {
                appDb.bookDao.updateTop(it.bookUrl, top)
            }
        }
    }

    fun updateOrder(books: List<Book>) {
        execute {
            appDb.bookDao.updateOrder(books)
        }
    }

    fun changeTo(
        oldBook: Book,
        source: BookSource,
        newBook: Book,
        toc: List<BookChapter>,
        onSuccess: () -> Unit = {},
    ) {
        execute {
            oldBook.migrateTo(newBook, toc)
            newBook.removeType(BookType.updateError)
            replaceBookAfterSourceChange(oldBook, newBook, toc, clearActiveReader = false)
        }.onSuccess {
            onSuccess()
        }
    }

    fun deleteBook(book: Book, deleteOriginal: Boolean = false) {
        deleteBooks(listOf(book), deleteOriginal)
    }

    fun deleteBooks(books: List<Book>, deleteOriginal: Boolean = false) {
        execute {
            books.forEach { book ->
                val source =
                    if (book.isLocal) null else appDb.bookSourceDao.getBookSource(book.origin)
                book.delete()
                if (book.isLocal) {
                    LocalBook.deleteBook(book, deleteOriginal)
                } else {
                    SourceCallBack.callBackBook(SourceCallBack.DEL_BOOK_SHELF, source, book)
                }
            }
        }
    }

    fun exportBookshelf(books: List<Book>?, success: (file: File) -> Unit) {
        execute {
            books?.let {
                val path = "${context.filesDir}/books.json"
                FileUtils.delete(path)
                val file = FileUtils.createFileWithReplace(path)
                val collections = appDb.bookCollectionDao.getAll()
                val collectionById = collections.associateBy { it.id }
                val linksByBook = appDb.bookCollectionDao.getAllLinks()
                    .groupBy({ it.bookUrl }, { it.collectionId })
                FileOutputStream(file).use { out ->
                    val writer = JsonWriter(OutputStreamWriter(out, "UTF-8"))
                    writer.setIndent("  ")
                    writer.beginArray()
                    books.forEach {
                        val bookMap = hashMapOf<String, Any?>()
                        bookMap["name"] = it.name
                        bookMap["author"] = it.author
                        bookMap["intro"] = it.getDisplayIntro()
                        bookMap["top"] = it.top
                        bookMap["order"] = it.order
                        val names = linksByBook[it.bookUrl].orEmpty()
                            .mapNotNull { id -> collectionById[id] }
                            .sortedBy { it.order }
                            .map { it.name }
                        if (names.isNotEmpty()) bookMap["collections"] = names
                        GSON.toJson(bookMap, bookMap::class.java, writer)
                    }
                    writer.endArray()
                    writer.close()
                }
                file
            } ?: throw NoStackTraceException("书籍不能为空")
        }.onSuccess {
            success(it)
        }.onError {
            context.toastOnUi("导出书籍出错\n${it.localizedMessage}")
        }
    }

    fun importBookshelf(str: String, groupId: Long) {
        execute {
            val text = str.trim()
            when {
                text.isAbsUrl() -> {
                    okHttpClient.newCallResponseBody {
                        url(text)
                    }.decompressed().text().let {
                        importBookshelf(it, groupId)
                    }
                }

                text.isJsonArray() -> {
                    importBookshelfByJson(text, groupId)
                }

                else -> {
                    throw NoStackTraceException("格式不对")
                }
            }
        }.onError {
            context.toastOnUi(it.localizedMessage ?: "ERROR")
        }
    }

    private fun importBookshelfByJson(json: String, groupId: Long) {
        execute {
            importBookshelfJson(json, groupId)
        }.onError {
            AppLog.put("导入书单失败\n${it.localizedMessage}", it, true)
        }.onSuccess {
            context.toastOnUi(R.string.success)
        }
    }

}

/** The file picker and system sharing use the same enabled-source matching. */
internal suspend fun importBookshelfJson(json: String, groupId: Long) = coroutineScope {
    val books = GSON.fromJsonArray<JsonObject>(json).getOrThrow().map { book ->
        val name = book.get("name")
        val author = book.get("author")
        require(name != null && name.isJsonPrimitive && name.asJsonPrimitive.isString)
        require(author == null || author.isJsonNull ||
            author.isJsonPrimitive && author.asJsonPrimitive.isString)
        ImportedBook(
            name = name.asString.also { require(it.isNotBlank()) },
            author = author?.takeUnless { it.isJsonNull }?.asString.orEmpty(),
            top = book.get("top")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }
                ?.asBoolean,
            order = book.get("order")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
                ?.asInt,
            collections = book.get("collections")?.takeIf { it.isJsonArray }?.asJsonArray
                ?.mapNotNull { element ->
                    element.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
                        ?.asString?.takeIf { it.isNotBlank() }
                }
                .orEmpty()
        )
    }.distinctBy { it.name to it.author }
    val sources = appDb.bookSourceDao.allEnabledPart
    val semaphore = Semaphore(AppConfig.threadCount)
    val collectionMutex = Mutex()
    val failures = books.map { item ->
        async {
            runCatching {
                semaphore.withPermit {
                    if (appDb.bookDao.has(item.name, item.author)) return@withPermit
                    val book = sources.firstNotNullOfOrNull { part ->
                        part.getBookSource()?.let {
                            WebBook.preciseSearchAwait(it, item.name, item.author).getOrNull()
                        }
                    } ?: throw NoStackTraceException("没有搜索到<${item.name}>${item.author}")
                    if (groupId > 0) book.group = groupId
                    item.top?.let { book.top = it }
                    item.order?.let { book.order = it }
                    book.savePreservingCustomCoverUrl()
                    if (item.collections.isNotEmpty()) {
                        collectionMutex.withLock {
                            item.collections.forEach { collectionName ->
                                val collectionId = ensureBookCollection(collectionName)
                                appDb.bookCollectionDao.addBooks(collectionId, listOf(book.bookUrl))
                            }
                        }
                    }
                }
            }.onFailure { currentCoroutineContext().ensureActive() }.exceptionOrNull()
        }
    }.awaitAll().filterNotNull()
    if (failures.isNotEmpty()) {
        throw NoStackTraceException(failures.joinToString("\n") { it.localizedMessage.orEmpty() })
    }
    Unit
}

private data class ImportedBook(
    val name: String,
    val author: String,
    val top: Boolean?,
    val order: Int?,
    val collections: List<String>,
)

private fun ensureBookCollection(name: String): Long {
    val dao = appDb.bookCollectionDao
    dao.getAll().firstOrNull { it.name == name }?.let { return it.id }
    return dao.insert(BookCollection(name = name, order = dao.maxOrder() + 1))
}
