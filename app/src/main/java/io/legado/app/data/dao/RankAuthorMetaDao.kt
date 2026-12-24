package io.legado.app.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import io.legado.app.data.entities.RankAuthorMeta

@Dao
interface RankAuthorMetaDao {

    @Query("select * from rank_author_meta where sourceId = :sourceId and bookId = :bookId")
    suspend fun get(sourceId: String, bookId: String): RankAuthorMeta?

    @Query("select * from rank_author_meta where sourceId = :sourceId and bookId in (:bookIds)")
    suspend fun getByBookIds(sourceId: String, bookIds: List<String>): List<RankAuthorMeta>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(meta: RankAuthorMeta)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(metas: List<RankAuthorMeta>)

    @Query("delete from rank_author_meta")
    suspend fun clearAll()
}
