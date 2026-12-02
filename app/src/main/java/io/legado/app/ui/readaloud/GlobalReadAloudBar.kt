package io.legado.app.ui.readaloud

import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import io.legado.app.R
import io.legado.app.constant.EventBus
import io.legado.app.databinding.ViewGlobalReadAloudBarBinding
import io.legado.app.model.ReadAloud
import io.legado.app.model.ReadBook
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.utils.observeEvent

/**
 * 全局朗读条：脱离阅读页后仍可在 App 内任意界面控制朗读。
 * 阅读页自身已有悬浮控件，故在 ReadBookActivity 上不挂载，避免重复。
 */
object GlobalReadAloudBar {

    private const val TAG = "global_read_aloud_bar"
    private const val DIALOG_TAG = "globalReadAloudDialog"

    fun attach(activity: AppCompatActivity) {
        if (activity is ReadBookActivity) return
        val container = activity.findViewById<FrameLayout>(android.R.id.content) ?: return
        if (container.findViewWithTag<View>(TAG) != null) return

        val binding = ViewGlobalReadAloudBarBinding.inflate(activity.layoutInflater)
        binding.root.tag = TAG
        val params = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        }
        container.addView(binding.root, params)
        activity.findViewById<View>(R.id.bottom_navigation_view)
            ?.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                updateBottomMargin(activity, binding.root)
            }
        updateBottomMargin(activity, binding.root)

        binding.ivGlobalAloudPlay.setOnClickListener {
            if (BaseReadAloudService.pause) {
                ReadAloud.resume(activity)
            } else {
                ReadAloud.pause(activity)
            }
        }
        binding.ivGlobalAloudNext.setOnClickListener {
            ReadAloud.nextChapter(activity)
        }
        binding.ivGlobalAloudClose.setOnClickListener {
            ReadAloud.stop(activity)
        }
        binding.root.setOnClickListener {
            if (activity.supportFragmentManager.findFragmentByTag(DIALOG_TAG) == null) {
                GlobalReadAloudDialog().show(
                    activity.supportFragmentManager,
                    DIALOG_TAG,
                )
            }
        }

        refresh(activity)
        activity.observeEvent<Int>(EventBus.ALOUD_STATE) { refresh(activity) }
    }

    private fun updateBottomMargin(activity: AppCompatActivity, bar: View) {
        val navigationHeight = activity.findViewById<View>(R.id.bottom_navigation_view)
            ?.takeIf { it.isVisible }?.height ?: 0
        val margin = (12 * activity.resources.displayMetrics.density).toInt() + navigationHeight
        val params = bar.layoutParams as? FrameLayout.LayoutParams ?: return
        if (params.bottomMargin != margin) {
            params.bottomMargin = margin
            bar.requestLayout()
        }
    }

    /**
     * 每次界面回到前台都刷新，覆盖「在阅读页启动朗读后返回书架」这类不走 onCreate 的场景。
     */
    fun refresh(activity: AppCompatActivity) {
        if (activity is ReadBookActivity) return
        val container = activity.findViewById<FrameLayout>(android.R.id.content) ?: return
        val bar = container.findViewWithTag<View>(TAG) ?: return
        val binding = ViewGlobalReadAloudBarBinding.bind(bar)

        val running = BaseReadAloudService.isRun
        bar.isVisible = running
        if (!running) return
        binding.tvGlobalAloudBook.text = BaseReadAloudService.speechBookName
            ?: ReadBook.book?.name.orEmpty()
        binding.tvGlobalAloudChapter.text = BaseReadAloudService.speechChapterTitle
            ?: ReadBook.curTextChapter?.title.orEmpty()
        binding.ivGlobalAloudPlay.setImageResource(
            if (BaseReadAloudService.pause) R.drawable.ic_play_24dp else R.drawable.ic_pause_24dp,
        )
        binding.ivGlobalAloudPlay.contentDescription = bar.context.getString(
            if (BaseReadAloudService.pause) R.string.resume else R.string.pause,
        )
    }
}
