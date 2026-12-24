package io.legado.app.ui.rank

import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import io.legado.app.R
import io.legado.app.base.BaseActivity
import io.legado.app.data.appDb
import io.legado.app.data.entities.RankBlocked
import io.legado.app.databinding.ActivityRankBlockedBinding
import io.legado.app.lib.theme.primaryColor
import io.legado.app.utils.setEdgeEffectColor
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class RankBlockedActivity : BaseActivity<ActivityRankBlockedBinding>(), RankBlockedAdapter.CallBack {

    override val binding by viewBinding(ActivityRankBlockedBinding::inflate)
    private val adapter by lazy { RankBlockedAdapter(this, this) }

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        binding.recyclerView.setEdgeEffectColor(primaryColor)
        binding.recyclerView.layoutManager = LinearLayoutManager(this)
        binding.recyclerView.adapter = adapter
        observeBlocks()
    }

    private fun observeBlocks() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                appDb.rankBlockedDao.flowAll().collect { items ->
                    adapter.setItems(items)
                    binding.tvEmpty.isVisible = items.isEmpty()
                }
            }
        }
    }

    override fun onCompatCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.main_rank_blocked, menu)
        return super.onCompatCreateOptionsMenu(menu)
    }

    override fun onCompatOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == R.id.menu_rank_blocked_clear) {
            // 直接清空并 toast（不弹确认框，与网页端一致）
            lifecycleScope.launch {
                withContext(Dispatchers.IO) { appDb.rankBlockedDao.clearAll() }
                toastOnUi(R.string.rank_blocked_clear_done)
            }
            return true
        }
        return super.onCompatOptionsItemSelected(item)
    }

    override fun unblock(item: RankBlocked) {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) { appDb.rankBlockedDao.delete(item.bookId) }
            toastOnUi(R.string.rank_unblocked_done)
        }
    }
}
