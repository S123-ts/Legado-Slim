package io.legado.app.ui.book.read.config

import android.content.SharedPreferences
import android.os.Bundle
import android.view.View
import android.view.ViewConfiguration
import androidx.preference.Preference
import io.legado.app.R
import io.legado.app.constant.EventBus
import io.legado.app.constant.PreferKey
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.prefs.fragment.PreferenceFragment
import io.legado.app.lib.theme.primaryColor
import io.legado.app.model.ReadBook
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.ui.book.read.page.provider.ChapterProvider
import io.legado.app.ui.config.ConfigActivity
import io.legado.app.ui.widget.number.NumberPickerDialog
import io.legado.app.utils.canvasrecorder.CanvasRecorderFactory
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.removePref
import io.legado.app.utils.setEdgeEffectColor
import io.legado.app.utils.showDialogFragment

/**
 * 阅读高级设置：显示/翻页的细节开关、排版、触控、选择与操作、菜单与工具栏。
 */
class ReadAdvancedConfigFragment : PreferenceFragment(),
    SharedPreferences.OnSharedPreferenceChangeListener {

    private val slopSquare by lazy { ViewConfiguration.get(requireContext()).scaledTouchSlop }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.pref_config_read_advanced)
        upPreferenceSummary(PreferKey.pageTouchSlop, slopSquare.toString())
        upPreferenceSummary(PreferKey.pullBookmarkDistance, (slopSquare * 6).toString())
        upPreferenceSummary(PreferKey.pageTouchClick, AppConfig.pageTouchClick.toString())
        if (!CanvasRecorderFactory.isSupport) {
            removePref(PreferKey.optimizeRender)
            preferenceScreen.removePreferenceRecursively(PreferKey.optimizeRender)
        }
        upVolumeKeyPageOnPlayEnabled()
    }

    override fun onResume() {
        super.onResume()
        // volumeKeyPage 在常用页，跨页沿用原来的依赖禁用语义
        upVolumeKeyPageOnPlayEnabled()
        preferenceManager
            .sharedPreferences
            ?.registerOnSharedPreferenceChangeListener(this)
    }

    private fun upVolumeKeyPageOnPlayEnabled() {
        findPreference<Preference>(PreferKey.volumeKeyPageOnPlay)?.isEnabled =
            getPrefBoolean(PreferKey.volumeKeyPage, true)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (activity is ConfigActivity) {
            activity?.setTitle(R.string.read_advanced_settings)
        }
        listView.setEdgeEffectColor(primaryColor)
    }

    override fun onPause() {
        preferenceManager
            .sharedPreferences
            ?.unregisterOnSharedPreferenceChangeListener(this)
        super.onPause()
    }

    override fun onSharedPreferenceChanged(
        sharedPreferences: SharedPreferences?,
        key: String?
    ) {
        val reader = activity as? ReadBookActivity
        val live = reader != null
        when (key) {
            PreferKey.readBodyToLh -> {
                if (reader != null) reader.recreate() else ReadConfigReplay.queueRecreate()
            }

            PreferKey.textFullJustify,
            PreferKey.textBottomJustify,
            PreferKey.hangingPunctuation,
            PreferKey.punctuationCompress,
            PreferKey.useZhLayout,
            PreferKey.adaptSpecialStyle -> {
                ReadConfigReplay.dispatchUpConfig(live, 5)
            }

            PreferKey.showFloatingButton -> {
                ReadConfigReplay.dispatchEvent(live, PreferKey.showFloatingButton)
            }

            PreferKey.doublePageHorizontal -> {
                if (reader != null) {
                    ChapterProvider.upLayout()
                    ReadBook.loadContent(false)
                } else {
                    ReadConfigReplay.dispatchUpConfig(false, 10, 5)
                }
            }

            PreferKey.showReadTitleChapterNameOnly,
            PreferKey.readBarStyleFollowPage -> {
                ReadConfigReplay.dispatchEvent(live, EventBus.UPDATE_READ_ACTION_BAR)
            }

            PreferKey.noAnimScrollPage -> {
                if (reader != null) {
                    ReadBook.callBack?.upPageAnim()
                } else {
                    ReadConfigReplay.dispatchUpConfig(false, 13)
                }
            }

            PreferKey.pullToToggleBookmark -> {
                if (reader != null) {
                    reader.upBookmarkIndicator()
                } else {
                    ReadConfigReplay.dispatchUpConfig(false, 2)
                }
            }

            PreferKey.optimizeRender -> {
                if (reader != null) {
                    ChapterProvider.upStyle()
                    ReadBook.callBack?.upPageAnim(true)
                    ReadBook.loadContent(false)
                } else {
                    ReadConfigReplay.dispatchUpConfig(false, 8, 5, 13)
                }
            }

            PreferKey.paddingDisplayCutouts -> {
                ReadConfigReplay.dispatchUpConfig(live, 2)
            }

            PreferKey.pageTouchSlop -> {
                upPreferenceSummary(key, AppConfig.pageTouchSlop.toString())
            }

            PreferKey.pullBookmarkDistance -> {
                upPreferenceSummary(key, AppConfig.pullBookmarkDistance.toString())
            }

            PreferKey.pageTouchClick -> {
                upPreferenceSummary(key, AppConfig.pageTouchClick.toString())
            }
        }
    }

    override fun onPreferenceTreeClick(preference: Preference): Boolean {
        when (preference.key) {
            "customPageKey" -> showDialogFragment<PageKeyDialog>()
            "customTextMenu" -> showDialogFragment<TextSelectMenuConfigDialog>()
            "customReaderMenu" -> showDialogFragment<ReaderMenuConfigDialog>()

            PreferKey.pageTouchSlop -> {
                NumberPickerDialog(requireContext())
                    .setTitle(getString(R.string.page_touch_slop_dialog_title))
                    .setMaxValue(9999)
                    .setMinValue(0)
                    .setValue(AppConfig.pageTouchSlop)
                    .show {
                        AppConfig.pageTouchSlop = it
                        ReadConfigReplay.dispatchUpConfig(activity is ReadBookActivity, 4)
                    }
            }

            PreferKey.pullBookmarkDistance -> {
                NumberPickerDialog(requireContext())
                    .setTitle(getString(R.string.pull_bookmark_distance_dialog_title))
                    .setMaxValue(9999)
                    .setMinValue(0)
                    .setValue(AppConfig.pullBookmarkDistance)
                    .show {
                        AppConfig.pullBookmarkDistance = it
                    }
            }

            PreferKey.pageTouchClick -> {
                NumberPickerDialog(requireContext())
                    .setTitle(getString(R.string.page_touch_click_dialog_title))
                    .setMaxValue(399)
                    .setMinValue(0)
                    .setValue(AppConfig.pageTouchClick)
                    .show {
                        AppConfig.pageTouchClick = it
                        ReadConfigReplay.dispatchUpConfig(activity is ReadBookActivity, 12)
                    }
            }
        }
        return super.onPreferenceTreeClick(preference)
    }

    @Suppress("SameParameterValue")
    private fun upPreferenceSummary(preferenceKey: String, value: String?) {
        val preference = findPreference<Preference>(preferenceKey) ?: return
        when (preferenceKey) {
            PreferKey.pageTouchSlop -> preference.summary =
                getString(R.string.page_touch_slop_summary, value)
            PreferKey.pullBookmarkDistance -> preference.summary =
                getString(R.string.pull_bookmark_distance_summary, value)
            PreferKey.pageTouchClick -> preference.summary =
                getString(R.string.page_touch_click_summary, value)
        }
    }

}
