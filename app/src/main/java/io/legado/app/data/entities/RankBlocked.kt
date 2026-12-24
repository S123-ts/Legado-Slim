package io.legado.app.data.entities

import androidx.room.Entity
import androidx.room.PrimaryKey

/** 拉黑记录：按 bookId 跟书走，与榜单行解耦（刷新/掉榜清理不动它） */
@Entity(tableName = "rank_blocked")
data class RankBlocked(
    @PrimaryKey var bookId: String = "",
    var title: String = "",          // 快照，供拉黑管理页展示
    var author: String = "",
    var blockedTime: Long = 0
)
