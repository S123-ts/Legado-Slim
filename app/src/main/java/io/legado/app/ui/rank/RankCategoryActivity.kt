package io.legado.app.ui.rank

import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import androidx.recyclerview.widget.GridLayoutManager
import io.legado.app.R
import io.legado.app.base.BaseActivity
import io.legado.app.constant.PreferKey
import io.legado.app.databinding.ActivityRankCategoryBinding
import io.legado.app.lib.theme.primaryColor
import io.legado.app.model.rank.RankCategoryDef
import io.legado.app.model.rank.RankCategorySelection
import io.legado.app.model.rank.RankSources
import io.legado.app.utils.getPrefStringSet
import io.legado.app.utils.putPrefStringSet
import io.legado.app.utils.removePref
import io.legado.app.utils.setEdgeEffectColor
import io.legado.app.utils.viewbindingdelegate.viewBinding
import splitties.init.appCtx

/**
 * 分类选择页：按来源 categories 顺序显示 displayName；点击切换即时落偏好。
 * 偏好语义：全选时删除键（未设置=默认全选），否则写显式集合（空集合=一个都不选）。
 */
class RankCategoryActivity : BaseActivity<ActivityRankCategoryBinding>(),
    RankCategoryAdapter.CallBack {

    override val binding by viewBinding(ActivityRankCategoryBinding::inflate)
    private val categories by lazy { RankSources.current().categories }
    private val selected = LinkedHashSet<String>()
    private val adapter by lazy { RankCategoryAdapter(this, selected, this) }

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        binding.recyclerView.setEdgeEffectColor(primaryColor)
        binding.recyclerView.layoutManager = GridLayoutManager(this, 2)
        binding.recyclerView.adapter = adapter
        val stored = appCtx.getPrefStringSet(PreferKey.rankSelectedCategories)?.toSet()
        selected.addAll(RankCategorySelection.selectedIds(stored, categories))
        adapter.setItems(categories.toList())
    }

    override fun onCompatCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.main_rank_category, menu)
        return super.onCompatCreateOptionsMenu(menu)
    }

    override fun onCompatOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.menu_rank_category_all -> selectAll()
            R.id.menu_rank_category_none -> clearAll()
            else -> return super.onCompatOptionsItemSelected(item)
        }
        return true
    }

    override fun onToggle(category: RankCategoryDef) {
        if (!selected.remove(category.id)) {
            selected.add(category.id)
        }
        persist()
        val index = adapter.getItems().indexOf(category)
        if (index >= 0) {
            adapter.notifyItemChanged(index + adapter.getHeaderCount())
        } else {
            adapter.notifyDataSetChanged()
        }
    }

    private fun selectAll() {
        selected.clear()
        categories.mapTo(selected) { it.id }
        persist()
        adapter.notifyDataSetChanged()
    }

    private fun clearAll() {
        selected.clear()
        persist()
        adapter.notifyDataSetChanged()
    }

    private fun persist() {
        if (selected.size == categories.size) {
            appCtx.removePref(PreferKey.rankSelectedCategories)
        } else {
            appCtx.putPrefStringSet(PreferKey.rankSelectedCategories, HashSet(selected))
        }
    }
}
