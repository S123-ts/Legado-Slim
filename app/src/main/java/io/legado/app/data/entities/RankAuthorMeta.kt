package io.legado.app.data.entities

import androidx.room.Entity

/** 作者信息按 (来源, bookId) 跟书走（掉榜重上不丢）；0=女 1=男；null=未补齐或掉榜无行兜底（显示层按频道兜底为男） */
@Entity(tableName = "rank_author_meta", primaryKeys = ["sourceId", "bookId"])
data class RankAuthorMeta(
    var sourceId: String = "fanqie",
    var bookId: String = "",
    var authorGender: Int? = null,
    var rating: Double? = null,      // 0–10；null=暂无评分
    var genderCheckedTime: Long = 0, // 0=未取过（性别只取一次）
    var ratingCheckedTime: Long = 0  // 0=未取过；超过 5 天重新取评分
)
