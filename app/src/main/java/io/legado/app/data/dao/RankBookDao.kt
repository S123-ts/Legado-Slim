package io.legado.app.data.dao

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import io.legado.app.data.entities.RankBook
import kotlinx.coroutines.flow.Flow

data class BookIdTime(
    val bookId: String = "",
    val createTime: Long = 0
)

/** 全部视图的查询结果：榜单行 + 作者信息 */
data class RankBookWithMeta(
    @Embedded val book: RankBook,
    var metaGender: Int? = null,
    var metaRating: Double? = null
)

@Dao
interface RankBookDao {

    /** 全部视图：只读当前来源的男频阅读榜，排除已拉黑；按阅读人数降序；去重（bookId）在 Kotlin 侧做 */
    @Query(
        """
        select r.sourceId, r.bookId, r.title, r.author, r.status, r.readCount, r.readCountRaw,
               r.lastChapter, r.updateTime, r.thumbUri, r.categoryCode, r.categoryName,
               r.gender, r.rankType, r.rank, r.wordCount, r.wordCountWan, r.createTime,
               r.fetchedAt, m.authorGender as metaGender, m.rating as metaRating
        from rank_books r
        left join rank_author_meta m on r.sourceId = m.sourceId and r.bookId = m.bookId
        left join rank_blocked b on r.bookId = b.bookId
        where r.rankType = 'read' and r.gender = 1 and r.sourceId = :sourceId
          and b.bookId is null
        order by r.readCountRaw desc, r.rank asc
        """
    )
    fun flowAllReadWithMeta(sourceId: String): Flow<List<RankBookWithMeta>>

    @Query("select bookId, createTime from rank_books where sourceId = :sourceId and categoryCode = :categoryCode and rankType = 'read' and bookId in (:bookIds)")
    suspend fun existingCreateTimes(sourceId: String, categoryCode: String, bookIds: List<String>): List<BookIdTime>

    /** 作者信息补齐用：当前来源全部榜单行按阅读人数降序（去重与待补筛选在仓库层做） */
    @Query("select * from rank_books where sourceId = :sourceId and rankType = 'read' and gender = 1 order by readCountRaw desc, rank asc")
    suspend fun getAllReadBooks(sourceId: String): List<RankBook>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(items: List<RankBook>)

    @Query("delete from rank_books where sourceId = :sourceId and categoryCode = :categoryCode and rankType = 'read' and bookId not in (:bookIds)")
    suspend fun pruneStale(sourceId: String, categoryCode: String, bookIds: List<String>)

    @Query("delete from rank_books")
    suspend fun clearAll()
}
