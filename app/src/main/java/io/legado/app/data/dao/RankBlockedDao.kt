package io.legado.app.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import io.legado.app.data.entities.RankBlocked
import kotlinx.coroutines.flow.Flow

@Dao
interface RankBlockedDao {

    @Query("select * from rank_blocked order by blockedTime desc")
    fun flowAll(): Flow<List<RankBlocked>>

    @Query("select * from rank_blocked order by blockedTime desc")
    suspend fun getAll(): List<RankBlocked>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(blocked: RankBlocked)

    @Query("delete from rank_blocked where bookId = :bookId")
    suspend fun delete(bookId: String)

    @Query("delete from rank_blocked")
    suspend fun clearAll()
}
