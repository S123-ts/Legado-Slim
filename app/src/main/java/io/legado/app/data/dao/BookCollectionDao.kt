package io.legado.app.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import io.legado.app.data.entities.BookCollection
import io.legado.app.data.entities.BookCollectionBook
import kotlinx.coroutines.flow.Flow

@Dao
interface BookCollectionDao {

    @Query("SELECT * FROM book_collections ORDER BY `order`, id")
    fun flowAll(): Flow<List<BookCollection>>

    @Query("SELECT * FROM book_collections ORDER BY `order`, id")
    fun getAll(): List<BookCollection>

    @Query("SELECT * FROM book_collections WHERE id = :id")
    fun getById(id: Long): BookCollection?

    @Query("SELECT * FROM book_collection_books")
    fun flowAllLinks(): Flow<List<BookCollectionBook>>

    @Query("SELECT * FROM book_collection_books")
    fun getAllLinks(): List<BookCollectionBook>

    @Query("SELECT COALESCE(MAX(`order`), 0) FROM book_collections")
    fun maxOrder(): Int

    @Query("SELECT COALESCE(MAX(`order`), 0) FROM book_collection_books WHERE collectionId = :collectionId")
    fun maxBookOrder(collectionId: Long): Int

    @Insert
    fun insert(collection: BookCollection): Long

    @Update
    fun update(collection: BookCollection)

    @Query("UPDATE book_collections SET name = :name WHERE id = :id")
    fun rename(id: Long, name: String)

    @Query("DELETE FROM book_collections WHERE id = :id")
    fun deleteById(id: Long)

    @Query("DELETE FROM book_collection_books WHERE collectionId = :collectionId")
    fun deleteLinksByCollection(collectionId: Long)

    @Query("DELETE FROM book_collection_books WHERE bookUrl IN (:bookUrls)")
    fun deleteLinksByBookUrls(bookUrls: List<String>)

    @Query("UPDATE OR IGNORE book_collection_books SET bookUrl = :newBookUrl WHERE bookUrl = :oldBookUrl")
    fun moveBookLinks(oldBookUrl: String, newBookUrl: String)

    /**
     * 换源后 bookUrl 变化时迁移书组关联；目标组已含新 URL 时丢弃旧关联。
     */
    @Transaction
    fun replaceBookUrl(oldBookUrl: String, newBookUrl: String) {
        if (oldBookUrl == newBookUrl) return
        moveBookLinks(oldBookUrl, newBookUrl)
        deleteLinksByBookUrls(listOf(oldBookUrl))
    }

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertLink(link: BookCollectionBook): Long

    @Query("DELETE FROM book_collection_books WHERE collectionId = :collectionId AND bookUrl IN (:bookUrls)")
    fun removeBooks(collectionId: Long, bookUrls: List<String>)

    @Transaction
    fun addBooks(collectionId: Long, bookUrls: Collection<String>) {
        var order = maxBookOrder(collectionId)
        bookUrls.forEach { bookUrl ->
            val inserted = insertLink(BookCollectionBook(collectionId, bookUrl, order + 1))
            if (inserted != -1L) {
                order++
            }
        }
    }

    @Transaction
    fun deleteCollection(collectionId: Long) {
        deleteLinksByCollection(collectionId)
        deleteById(collectionId)
    }
}
