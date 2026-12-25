package io.legado.app.ui.book.read.config

import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.SeekBar
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.databinding.DialogReadAloudSpeedBinding
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.bottomBackground
import io.legado.app.lib.theme.getPrimaryTextColor
import io.legado.app.model.ReadAloud
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.widget.seekbar.SeekBarChangeListener
import io.legado.app.utils.ColorUtils
import io.legado.app.utils.viewbindingdelegate.viewBinding

/** 听书设置的「语速」二级面板。 */
class ReadAloudSpeedDialog : BaseDialogFragment(R.layout.dialog_read_aloud_speed) {

    private val binding by viewBinding(DialogReadAloudSpeedBinding::bind)

    override fun onStart() {
        super.onStart()
        dialog?.window?.run {
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setBackgroundDrawableResource(R.color.transparent)
            decorView.setPadding(0, 0, 0, 0)
            val attr = attributes
            // 二级面板要压住父设置面板，加一层遮罩区分层级
            attr.dimAmount = 0.45f
            attr.gravity = Gravity.BOTTOM
            attributes = attr
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            if (!AppConfig.isEInkMode) {
                setWindowAnimations(R.style.DialogAnimBottomSheet)
            }
        }
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        val bg = requireContext().bottomBackground
        val primary = requireContext().getPrimaryTextColor(ColorUtils.isColorLight(bg))
        val secondary = ColorUtils.withAlpha(primary, .72f)
        (binding.llCard.background.mutate() as GradientDrawable).setColor(bg)
        binding.tvTitle.setTextColor(primary)
        binding.tvReset.setTextColor(primary)
        binding.tvSpeedValue.setTextColor(secondary)

        binding.ivClose.setOnClickListener { dismiss() }
        binding.tvReset.setOnClickListener {
            binding.seekSpeed.progress = AppConfig.defaultSpeechRate
            applyRate(AppConfig.defaultSpeechRate)
        }
        binding.seekSpeed.progress = AppConfig.ttsSpeechRate
        upSpeedText(AppConfig.ttsSpeechRate)
        binding.seekSpeed.setOnSeekBarChangeListener(object : SeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                super.onProgressChanged(seekBar, progress, fromUser)
                upSpeedText(progress)
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                applyRate(seekBar.progress)
            }
        })
    }

    private fun applyRate(rate: Int) {
        AppConfig.ttsSpeechRate = rate
        ReadAloud.upTtsSpeechRate(requireContext())
        if (BaseReadAloudService.isRun && !BaseReadAloudService.pause) {
            ReadAloud.pause(requireContext())
            ReadAloud.resume(requireContext())
        }
        parentFragmentManager.setFragmentResult(
            ReadAloudSettingsDialog.SpeedResultKey,
            Bundle.EMPTY,
        )
    }

    private fun upSpeedText(value: Int) {
        binding.tvSpeedValue.text = "${(value + 5) / 10f}x"
    }
}
