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
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.lib.prefs.fragment.PreferenceFragment
import io.legado.app.lib.theme.primaryColor
import io.legado.app.model.ReadBook
import io.legado.app.ui.book.read.BaseReadBookActivity
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.ui.book.read.page.provider.ChapterProvider
import io.legado.app.ui.config.ConfigActivity
import io.legado.app.ui.widget.number.NumberPickerDialog
import io.legado.app.utils.canvasrecorder.CanvasRecorderFactory
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.postEvent
import io.legado.app.utils.removePref
import io.legado.app.utils.setEdgeEffectColor
import io.legado.app.utils.showDialogFragment

class ReadConfigFragment : PreferenceFragment(),
    SharedPreferences.OnSharedPreferenceChangeListener {

    private val slopSquare by lazy { ViewConfiguration.get(requireContext()).scaledTouchSlop }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.pref_config_read)
        upPreferenceSummary(PreferKey.pageTouchSlop, slopSquare.toString())
        upPreferenceSummary(PreferKey.pullBookmarkDistance, (slopSquare * 6).toString())
        upPreferenceSummary(PreferKey.pageTouchClick, AppConfig.pageTouchClick.toString())
        if (!CanvasRecorderFactory.isSupport) {
            removePref(PreferKey.optimizeRender)
            preferenceScreen.removePreferenceRecursively(PreferKey.optimizeRender)
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (activity is ConfigActivity) {
            activity?.setTitle(R.string.read_setting)
        }
        listView.setEdgeEffectColor(primaryColor)
    }

    override fun onResume() {
        super.onResume()
        preferenceManager
            .sharedPreferences
            ?.registerOnSharedPreferenceChangeListener(this)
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
        when (key) {
            PreferKey.readBodyToLh -> (activity as? ReadBookActivity)?.recreate()
            PreferKey.hideStatusBar -> {
                ReadBookConfig.hideStatusBar = getPrefBoolean(PreferKey.hideStatusBar)
                postEvent(EventBus.UP_CONFIG, arrayListOf(0, 2))
            }

            PreferKey.hideNavigationBar -> {
                ReadBookConfig.hideNavigationBar = getPrefBoolean(PreferKey.hideNavigationBar)
                postEvent(EventBus.UP_CONFIG, arrayListOf(0, 2))
            }

            PreferKey.keepLight -> postEvent(key, true)
            PreferKey.textSelectAble -> postEvent(key, getPrefBoolean(key))
            PreferKey.screenOrientation -> {
                (activity as? ReadBookActivity)?.setOrientation()
            }

            PreferKey.textFullJustify,
            PreferKey.textBottomJustify,
            PreferKey.hangingPunctuation,
            PreferKey.punctuationCompress,
            PreferKey.useZhLayout,
            PreferKey.adaptSpecialStyle -> {
                postEvent(EventBus.UP_CONFIG, arrayListOf(5))
            }

            PreferKey.showFloatingButton -> {
                postEvent(PreferKey.showFloatingButton, "")
            }

            PreferKey.doublePageHorizontal -> {
                if (activity is ReadBookActivity) {
                    ChapterProvider.upLayout()
                    ReadBook.loadContent(false)
                }
            }

            PreferKey.showReadTitleAddition,
            PreferKey.showReadTitleChapterNameOnly,
            PreferKey.readBarStyleFollowPage -> {
                postEvent(EventBus.UPDATE_READ_ACTION_BAR, true)
            }

            PreferKey.progressBarBehavior -> {
                postEvent(EventBus.UP_SEEK_BAR, true)
            }

            PreferKey.noAnimScrollPage -> {
                ReadBook.callBack?.upPageAnim()
            }

            PreferKey.pullToToggleBookmark -> {
                (activity as? ReadBookActivity)?.upBookmarkIndicator()
            }

            PreferKey.optimizeRender -> {
                if (activity is ReadBookActivity) {
                    ChapterProvider.upStyle()
                    ReadBook.callBack?.upPageAnim(true)
                    ReadBook.loadContent(false)
                }
            }

            PreferKey.paddingDisplayCutouts -> {
                postEvent(EventBus.UP_CONFIG, arrayListOf(2))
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
            "customPageKey" -> PageKeyDialog(requireContext()).show()
            "clickRegionalConfig" -> {
                val readerHost = activity as? BaseReadBookActivity
                if (readerHost != null) {
                    readerHost.openReaderPanel(ClickActionConfigDialog())
                } else {
                    showDialogFragment<ClickActionConfigDialog>()
                }
            }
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
                        postEvent(EventBus.UP_CONFIG, arrayListOf(4))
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
                        postEvent(EventBus.UP_CONFIG, arrayListOf(12))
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
