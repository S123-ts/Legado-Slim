package io.legado.app.data.entities

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 书架书组：把多本书收在一起，在书架上只占一行（列表）或一格（网格三列）。
 */
@Entity(tableName = "book_collections")
data class BookCollection(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    var name: String = "",
    var order: Int = 0,
)

/**
 * 书组与书籍的多对多关系，一本书可以同时属于多个书组。
 */
@Entity(tableName = "book_collection_books", primaryKeys = ["collectionId", "bookUrl"])
data class BookCollectionBook(
    val collectionId: Long = 0,
    val bookUrl: String = "",
    val order: Int = 0,
)
