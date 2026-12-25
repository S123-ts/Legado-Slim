package io.legado.app.ui.main.rank

import android.os.Bundle
import io.legado.app.base.BaseActivity
import io.legado.app.databinding.ActivityRankBinding
import io.legado.app.utils.viewbindingdelegate.viewBinding

/** 独立榜单页：由订阅页「榜单」入口打开，内容由 [RankFragment] 承载 */
class RankActivity : BaseActivity<ActivityRankBinding>() {

    override val binding by viewBinding(ActivityRankBinding::inflate)

    override fun onActivityCreated(savedInstanceState: Bundle?) {
    }
}
