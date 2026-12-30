package io.legado.app.ui.main.bookshelf.shelf

import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookCollection
import io.legado.app.data.entities.BookCollectionBook
import io.legado.app.data.entities.BookshelfBook
import io.legado.app.utils.cnCompare
import kotlin.math.max

/**
 * 书架根层显示的书组条目：收起后只占一行（列表）或一格（网格三列）。
 */
data class ShelfCollectionItem(
    val collection: BookCollection,
    val books: List<Book>,
    val previewBooks: List<BookshelfBook>,
) {
    val coverSignature: List<List<String?>> = previewBooks.map { book ->
        listOf(
            book.bookUrl,
            book.displayCover,
            book.name,
            book.author,
            book.coverSourceOrigin,
        )
    }
}

internal fun Book.toBookshelfBook(): BookshelfBook {
    return BookshelfBook(
        bookUrl = bookUrl,
        origin = origin,
        name = name,
        author = author,
        coverUrl = coverUrl,
        customCoverUrl = customCoverUrl,
        type = type,
        group = group,
        hasUserGroup = false,
        latestChapterTime = latestChapterTime,
        durChapterTime = durChapterTime,
        order = order,
        persistedCoverUrl = persistedCoverUrl,
    )
}

internal fun sortShelfBooks(books: List<Book>, sort: Int): List<Book> {
    val topFirst = compareByDescending<Book> { it.top }
    return when (sort) {
        1 -> books.sortedWith(topFirst.thenByDescending { it.latestChapterTime })
        2 -> books.sortedWith(
            topFirst.then { first, second -> first.name.cnCompare(second.name) }
        )

        3 -> books.sortedWith(topFirst.thenBy { it.order })
        4 -> books.sortedWith(
            topFirst.thenByDescending { max(it.latestChapterTime, it.durChapterTime) }
        )

        5 -> books.sortedWith(
            topFirst.then { first, second -> first.author.cnCompare(second.author) }
        )

        else -> books.sortedWith(topFirst.thenByDescending { it.durChapterTime })
    }
}

/**
 * 根书架：未加入任何书组的书按当前排序平铺在前，书组条目统一排在末尾（空书组也保留以便进入后改名/解散）。
 * 加入书组的书不再单独出现在根层，只在组内视图显示；一本书可属于多个书组。
 */
internal fun buildShelfRootItems(
    collections: List<BookCollection>,
    shelfBooks: List<Book>,
    links: List<BookCollectionBook>,
    sort: Int,
): List<Any> {
    val booksByUrl = shelfBooks.associateBy { it.bookUrl }
    val linksByCollection = links.groupBy { it.collectionId }
    val linkedBookUrls = links.mapTo(HashSet()) { it.bookUrl }
    val items = ArrayList<Any>(collections.size + shelfBooks.size)
    items.addAll(sortShelfBooks(shelfBooks.filter { it.bookUrl !in linkedBookUrls }, sort))
    collections.sortedWith(compareBy({ it.order }, { it.id })).forEach { collection ->
        val collectionLinks = linksByCollection[collection.id].orEmpty()
        val books = collectionLinks
            .sortedBy { it.order }
            .mapNotNull { booksByUrl[it.bookUrl] }
        val sorted = sortShelfBooks(books, sort)
        items.add(
            ShelfCollectionItem(
                collection = collection,
                books = sorted,
                previewBooks = sorted.take(4).map { it.toBookshelfBook() },
            )
        )
    }
    return items
}

internal fun buildCollectionBooks(
    collectionId: Long,
    shelfBooks: List<Book>,
    links: List<BookCollectionBook>,
    sort: Int,
): List<Book> {
    val booksByUrl = shelfBooks.associateBy { it.bookUrl }
    val books = links
        .filter { it.collectionId == collectionId }
        .sortedBy { it.order }
        .mapNotNull { booksByUrl[it.bookUrl] }
    return sortShelfBooks(books, sort)
}
