package io.legado.app.data.entities

import io.legado.app.data.appDb
import io.legado.app.model.ReadBook

/** 替换书籍并同步书组关联：bookUrl 变化时迁移书组链接（bookDao.replace 的调用点统一走这里） */
fun replaceBookRow(oldBook: Book, newBook: Book) {
    appDb.runInTransaction {
        appDb.bookDao.replace(oldBook, newBook)
        if (oldBook.bookUrl != newBook.bookUrl) {
            appDb.bookCollectionDao.replaceBookUrl(oldBook.bookUrl, newBook.bookUrl)
        }
    }
}

/** Commit the new book, its chapters and memo together after source loading has succeeded. */
fun replaceBookAfterSourceChange(
    oldBook: Book?, newBook: Book, chapters: List<BookChapter>, clearActiveReader: Boolean = true,
) {
    oldBook?.saveReadRecordSnapshot()
    appDb.runInTransaction {
        if (oldBook == null) {
            appDb.bookDao.insert(newBook)
        } else {
            appDb.bookDao.replace(oldBook, newBook)
            if (oldBook.bookUrl != newBook.bookUrl) {
                appDb.bookCollectionDao.replaceBookUrl(oldBook.bookUrl, newBook.bookUrl)
            }
        }
        appDb.bookChapterDao.insert(*chapters.toTypedArray())
    }
    if (clearActiveReader && oldBook != null && ReadBook.book?.bookUrl == oldBook.bookUrl) ReadBook.book = null
}
