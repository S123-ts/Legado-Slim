package io.legado.app.ui.config

import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.constant.IntentAction
import io.legado.app.databinding.DialogReaderWebBinding
import io.legado.app.help.readerweb.ReaderWebState
import io.legado.app.lib.theme.primaryColor
import io.legado.app.service.ReaderWebService
import io.legado.app.utils.sendToClip
import io.legado.app.utils.setLayout
import io.legado.app.utils.startService
import io.legado.app.utils.stopService
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import splitties.views.onClick
import java.util.Locale

class ReaderWebDialog : BaseDialogFragment(R.layout.dialog_reader_web) {

    private val binding by viewBinding(DialogReaderWebBinding::bind)
    private var currentLink: String? = null
    private var currentPassword: String? = null
    private var lastRenderKey: String? = null

    override fun onStart() {
        super.onStart()
        setLayout(0.92f, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        // 每次打开弹窗都刷新访问密码，旧密码立即失效
        ReaderWebState.refreshPassword()
        binding.toolBar.setBackgroundColor(primaryColor)
        binding.tvClose.onClick { dismiss() }
        binding.tvCopy.onClick {
            val link = currentLink ?: return@onClick
            requireContext().sendToClip(link)
            toastOnUi(R.string.reader_web_link_copied)
        }
        binding.tvCopyPassword.onClick {
            val password = currentPassword ?: return@onClick
            requireContext().sendToClip(password)
            toastOnUi(R.string.reader_web_password_copied)
        }
        binding.tvRefreshPassword.onClick {
            ReaderWebState.refreshPassword()
            refresh()
        }
        binding.cbOnlyLoggedIn.setOnCheckedChangeListener { _, checked ->
            ReaderWebState.setOnlyLoggedIn(checked)
        }
        binding.tvUnban.onClick {
            ReaderWebState.clearAllAuthFailures()
            refresh()
        }
        binding.tvToggle.onClick {
            val context = requireContext()
            val status = ReaderWebState.status
            if (status == ReaderWebState.Status.RUNNING || status == ReaderWebState.Status.STARTING) {
                context.stopService<ReaderWebService>()
                ReaderWebState.markStopped()
                lastRenderKey = null
                refresh()
            } else {
                runCatching {
                    context.startService<ReaderWebService> { action = IntentAction.start }
                }.onFailure {
                    toastOnUi(it.localizedMessage ?: "启动失败")
                }
            }
        }
        lifecycleScope.launch {
            while (isActive) {
                refresh()
                delay(500)
            }
        }
    }

    private fun refresh() {
        if (!isAdded) return
        val status = ReaderWebState.status
        val link = if (status == ReaderWebState.Status.RUNNING) {
            ReaderWebState.urls().firstOrNull()
        } else {
            null
        }
        val password = ReaderWebState.currentPassword()
        val renderKey = "$status|${ReaderWebState.lastError}|$link|$password"
        if (renderKey != lastRenderKey) {
            lastRenderKey = renderKey
            currentLink = link
            currentPassword = password
            binding.tvStatus.text = when (status) {
                ReaderWebState.Status.RUNNING -> {
                    if (link == null) getString(R.string.reader_web_no_network)
                    else getString(R.string.reader_web_running)
                }

                ReaderWebState.Status.STARTING -> getString(R.string.reader_web_starting)
                ReaderWebState.Status.FAILED -> {
                    getString(R.string.reader_web_failed, ReaderWebState.lastError.orEmpty())
                }

                ReaderWebState.Status.STOPPED -> getString(R.string.reader_web_stopped)
            }
            binding.tvLink.isVisible = link != null
            binding.tvLink.text = link.orEmpty()
            binding.tvCopy.isVisible = link != null
            binding.tvToggle.setText(
                if (status == ReaderWebState.Status.RUNNING || status == ReaderWebState.Status.STARTING) {
                    R.string.stop
                } else {
                    R.string.reader_web_start
                }
            )
        }
        val showPassword = link != null
        binding.tvPassword.isVisible = showPassword
        binding.tvCopyPassword.isVisible = showPassword
        binding.tvRefreshPassword.isVisible = showPassword
        if (showPassword) {
            val remaining = formatRemaining(ReaderWebState.passwordRemainingMs())
            binding.tvPassword.text = getString(R.string.reader_web_password, password, remaining)
        }
        val onlyLoggedIn = ReaderWebState.isOnlyLoggedIn()
        if (binding.cbOnlyLoggedIn.isChecked != onlyLoggedIn) {
            binding.cbOnlyLoggedIn.isChecked = onlyLoggedIn
        }
        val bannedCount = ReaderWebState.bannedIpCount()
        binding.rowBanned.isVisible = bannedCount > 0
        if (bannedCount > 0) {
            binding.tvBanned.text = getString(R.string.reader_web_banned_ips, bannedCount)
        }
    }

    private fun formatRemaining(ms: Long): String {
        val totalSeconds = ((ms + 999) / 1000).coerceAtLeast(0)
        return String.format(Locale.US, "%d:%02d", totalSeconds / 60, totalSeconds % 60)
    }
}
