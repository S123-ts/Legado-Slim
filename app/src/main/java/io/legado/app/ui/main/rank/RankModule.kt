package io.legado.app.ui.main.rank

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.fragment.app.Fragment
import io.legado.app.ui.config.RankConfigFragment

/**
 * 榜单模块单一入口：共享层只通过本对象接入（订阅页入口、设置页入口）。
 * 删除榜单模块时删本包与共享层对 RankModule 的引用即可。
 */
object RankModule {
    const val SETTINGS_PREF_KEY = "rankSetting"   // 对应 pref_config_advanced.xml 的 android:key
    const val SETTINGS_TAG = "rankConfig"         // 对应 ConfigActivity 的 configTag

    /** 订阅页头部「榜单」入口：打开独立榜单页（Activity 上下文同任务栈启动，返回回原页） */
    fun start(context: Context) {
        val intent = Intent(context, RankActivity::class.java)
        if (context !is Activity) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    val settingsFragmentClass: Class<out Fragment> get() = RankConfigFragment::class.java
}
