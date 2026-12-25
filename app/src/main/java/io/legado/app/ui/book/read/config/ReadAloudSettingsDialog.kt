package io.legado.app.ui.book.read.config

import android.content.DialogInterface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.fragment.app.setFragmentResultListener
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.constant.EventBus
import io.legado.app.databinding.DialogReadAloudSettingsBinding
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.bottomBackground
import io.legado.app.lib.theme.getPrimaryTextColor
import io.legado.app.model.ReadAloud
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.ui.widget.dialog.SleepTimerDialog
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.observeEvent
import io.legado.app.utils.viewbindingdelegate.viewBinding

/**
 * 书内浮条打开的「听书设置」：定时关闭、语速、音色，每行进二级面板。
 * 更完整的朗读偏好仍从阅读菜单「朗读」进入旧控制面板。
 */
class ReadAloudSettingsDialog : BaseDialogFragment(R.layout.dialog_read_aloud_settings),
    SleepTimerDialog.CallBack,
    SpeakEngineDialog.CallBack {

    private val binding by viewBinding(DialogReadAloudSettingsBinding::bind)

    override fun onStart() {
        super.onStart()
        dialog?.window?.run {
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setBackgroundDrawableResource(R.color.transparent)
            decorView.setPadding(0, 0, 0, 0)
            val attr = attributes
            attr.dimAmount = 0.45f
            attr.gravity = Gravity.BOTTOM
            attributes = attr
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            if (!AppConfig.isEInkMode) {
                setWindowAnimations(R.style.DialogAnimBottomSheet)
            }
        }
    }

    override fun onDismiss(dialog: DialogInterface) {
        super.onDismiss(dialog)
        (activity as? ReadBookActivity)?.let { if (it.bottomDialog > 0) it.bottomDialog-- }
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        val readBookActivity = activity as? ReadBookActivity
        if (readBookActivity != null && readBookActivity.bottomDialog++ > 0) {
            dismiss()
            return
        }
        val bg = requireContext().bottomBackground
        val primary = requireContext().getPrimaryTextColor(ColorUtils.isColorLight(bg))
        // 副文字按卡片的明暗取色，避免应用夜间主题的浅色文字落在浅色卡片上看不清
        val secondary = ColorUtils.withAlpha(primary, .72f)
        (binding.llCard.background.mutate() as GradientDrawable).setColor(bg)
        binding.run {
            tvTitle.setTextColor(primary)
            tvTimerTitle.setTextColor(primary)
            tvSpeedTitle.setTextColor(primary)
            tvEngineTitle.setTextColor(primary)
            tvTimerSummary.setTextColor(secondary)
            tvSpeedValue.setTextColor(secondary)
            tvEngineSummary.setTextColor(secondary)
            listOf(ivChevronTimer, ivChevronSpeed, ivChevronEngine).forEach {
                it.setColorFilter(secondary)
            }
        }
        initData()
        initEvent()
    }

    private fun initData() = binding.run {
        upTimerSummary()
        upEngineSummary()
        upSpeedValue()
    }

    private fun initEvent() = binding.run {
        ivClose.setOnClickListener { dismiss() }
        llTimer.setOnClickListener {
            SleepTimerDialog.newInstance(
                BaseReadAloudService.timeMinute,
                BaseReadAloudService.chapterToStop,
            ).show(childFragmentManager, "readAloudSleepTimer")
        }
        llSpeed.setOnClickListener {
            ReadAloudSpeedDialog().show(childFragmentManager, "readAloudSpeed")
        }
        llEngine.setOnClickListener {
            SpeakEngineDialog().show(childFragmentManager, "readAloudSpeakEngine")
        }
        // 二级面板改完语速后刷新行尾数值
        childFragmentManager.setFragmentResultListener(
            SpeedResultKey,
            this@ReadAloudSettingsDialog,
        ) { _, _ ->
            upSpeedValue()
        }
    }

    private fun upTimerSummary() {
        binding.tvTimerSummary.text = when {
            BaseReadAloudService.chapterToStop > 0 -> getString(
                R.string.sleep_timer_chapters,
                BaseReadAloudService.chapterToStop,
            )

            BaseReadAloudService.timeMinute > 0 -> getString(
                R.string.timer_m,
                BaseReadAloudService.timeMinute,
            )

            else -> getString(R.string.timer_not_set)
        }
    }

    private fun upEngineSummary() {
        binding.tvEngineSummary.text = ReadAloud.getEngineName(requireContext())
    }

    private fun upSpeedValue() {
        binding.tvSpeedValue.text = "${(AppConfig.ttsSpeechRate + 5) / 10f}x"
    }

    override fun onSleepTimerMinute(minute: Int) {
        ReadAloud.setTimer(requireContext(), minute)
        upTimerSummary()
    }

    override fun onSleepTimerChapter(count: Int) {
        ReadAloud.setChapterStop(requireContext(), count)
        upTimerSummary()
    }

    override fun upSpeakEngineSummary() {
        upEngineSummary()
    }

    override fun observeLiveBus() {
        observeEvent<Int>(EventBus.ALOUD_STATE) { upTimerSummary() }
        observeEvent<Int>(EventBus.READ_ALOUD_DS) { upTimerSummary() }
        observeEvent<Int>(EventBus.READ_ALOUD_CHAPTER_STOP) { upTimerSummary() }
    }

    companion object {
        const val SpeedResultKey = "readAloudSpeed"
    }
}
