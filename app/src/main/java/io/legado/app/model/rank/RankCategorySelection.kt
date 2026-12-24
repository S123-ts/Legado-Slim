package io.legado.app.model.rank

import io.legado.app.data.dao.RankBookWithMeta

/**
 * 已选分类口径（来源无关，纯函数便于单测；见方案 §13.4 M5.1）：
 * - stored == null（从未设置）→ 默认全选当前来源全部分类；
 * - stored 非 null → 与当前来源 categories 求交集（未知 id 丢弃）；交集为空 = 一个都不选；
 * - 结果顺序始终跟随来源 categories 顺序（抓取顺序）。
 */
object RankCategorySelection {

    fun selectedIds(stored: Set<String>?, categories: List<RankCategoryDef>): Set<String> {
        val known = categories.mapTo(LinkedHashSet()) { it.id }
        if (stored == null) return known
        return known.filterTo(LinkedHashSet()) { it in stored }
    }

    fun selectedCategories(
        stored: Set<String>?,
        categories: List<RankCategoryDef>
    ): List<RankCategoryDef> {
        val selected = selectedIds(stored, categories)
        return categories.filter { it.id in selected }
    }

    fun count(stored: Set<String>?, categories: List<RankCategoryDef>): Int =
        selectedIds(stored, categories).size

    /**
     * 列表过滤：**必须先按已选分类过滤，再去重**（同一本书挂多分类时，
     * 先去重保留的最热行可能来自未选分类）。空集合直接返回空列表。
     */
    fun filterBooks(
        list: List<RankBookWithMeta>,
        selectedIds: Set<String>
    ): List<RankBookWithMeta> {
        if (selectedIds.isEmpty()) return emptyList()
        return list.filter { it.book.categoryCode in selectedIds }
    }
}
