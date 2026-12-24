package io.legado.app.data.entities

import androidx.room.Entity
import androidx.room.Index

@Entity(
    tableName = "rank_books",
    primaryKeys = ["sourceId", "bookId", "categoryCode", "rankType"],
    indices = [Index(value = ["sourceId", "categoryCode", "rankType", "rank"])]
)
data class RankBook(
    var sourceId: String = "fanqie",  // 来源标识（RankSource.id）；由壳层落库前统一盖章
    var bookId: String = "",
    var title: String = "",
    var author: String = "",
    var status: String = "",          // "ongoing" / "done" / ""（解析层归一；上游 0=已完结，其余=连载中）
    var readCount: String = "",
    var readCountRaw: Long = 0,
    var lastChapter: String = "",
    var updateTime: String = "",
    var thumbUri: String = "",
    var categoryCode: String = "",
    var categoryName: String = "",
    var gender: Int = 1,              // 一期恒为 1（男频）
    var rankType: String = "read",    // 一期恒为 read
    var rank: Int = 0,                // 该分类榜内的名次
    var wordCount: String = "",       // 展示用："43.9万"
    var wordCountWan: Double = 0.0,   // 筛选用数值（万字）；缺失为 0
    var createTime: Long = 0,         // 首次入榜毫秒时间戳（upsert 不覆盖）
    var fetchedAt: Long = 0           // 最近一次抓取成功时间（毫秒）
)
