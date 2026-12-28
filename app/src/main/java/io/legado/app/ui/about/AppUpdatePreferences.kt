package io.legado.app.ui.about

import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import io.legado.app.R
import io.legado.app.constant.AppConst.appInfo
import io.legado.app.help.config.LocalConfig
import io.legado.app.ui.widget.dialog.TextDialog
import io.legado.app.utils.showDialogFragment

/**
 * 「检查更新 / 更新日志」两个入口的共用逻辑。
 * 入口在设置的「我的」页「更新与关于」分组（`MyFragment` 加载），关于页不再保留这两项。
 */
object AppUpdatePreferences {

    const val APP_UPDATE = "app_update"
    const val BOOKSOURCE_UPDATE = "booksource_update"
    const val UPDATE_LOG = "update_log"

    /**
     * 更新日志版本号与书源版本号可能变，每次回到页面都重新取
     */
    fun refreshSummary(fragment: PreferenceFragmentCompat) {
        fragment.findPreference<Preference>(UPDATE_LOG)?.summary =
            "${fragment.getString(R.string.version)} ${appInfo.versionName}"
        fragment.findPreference<Preference>(APP_UPDATE)?.summary = null
        fragment.findPreference<Preference>(BOOKSOURCE_UPDATE)?.summary =
            fragment.getString(R.string.booksource_latest_version) +
                    " ${LocalConfig.onlineBookSourceVersion}"
    }

    fun onPreferenceClick(fragment: PreferenceFragmentCompat, key: String?): Boolean {
        when (key) {
            UPDATE_LOG -> {
                val mdText = String(
                    fragment.requireContext().assets.open("updateLog.md").readBytes()
                )
                fragment.showDialogFragment(
                    TextDialog(fragment.getString(R.string.update_log), mdText, TextDialog.Mode.MD)
                )
            }

            APP_UPDATE -> fragment.showDialogFragment<AppUpdateDialog>()
            BOOKSOURCE_UPDATE -> fragment.showDialogFragment<BookSourceUpdateDialog>()
            else -> return false
        }
        return true
    }

}
