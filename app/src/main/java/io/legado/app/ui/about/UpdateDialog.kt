package io.legado.app.ui.about

import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import io.legado.app.R
import io.legado.app.base.BaseDialogFragment
import io.legado.app.constant.AppConst
import io.legado.app.data.entities.BookSource
import io.legado.app.databinding.DialogUpdateBinding
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.LocalConfig
import io.legado.app.help.source.BuiltinSourceSync
import io.legado.app.help.update.AppUpdate
import io.legado.app.help.update.BookSourceUpdate
import io.legado.app.lib.theme.primaryColor
import io.legado.app.model.Download
import io.legado.app.model.RuleUpdate
import io.legado.app.ui.association.ImportBookSourceDialog
import io.legado.app.utils.ConvertUtils
import io.legado.app.utils.GSON
import io.legado.app.utils.fromJsonArray
import io.legado.app.utils.setLayout
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding

/**
 * 统一检查更新：应用与书源共用同一套通道配置，一次检测同时查询两项，
 * 哪一项有新版本就更新哪一项（都有则先同步书源再下载安装应用）。
 * 书源包带编号时按编号同步内置源，无编号时交给 [ImportBookSourceDialog] 勾选导入。
 */
class UpdateDialog : BaseDialogFragment(R.layout.dialog_update) {

    private val binding by viewBinding(DialogUpdateBinding::bind)

    private var appManifest: AppUpdate.ReleaseManifest? = null
    private var appNewer = false
    private var appFinished = false
    private var appErrorText: String? = null

    private var sourceManifest: BookSourceUpdate.SourceManifest? = null
    private var sourceNewer = false
    private var sourceFinished = false
    private var sourceApplying = false
    private var sourceErrorText: String? = null

    private var baseUrl: String? = null
    private var checking = false
    private var updating = false
    private var pendingChecks = 0

    override fun onStart() {
        super.onStart()
        setLayout(0.92f, 0.82f)
    }

    override fun onFragmentCreated(view: View, savedInstanceState: Bundle?) {
        binding.run {
            toolBar.setBackgroundColor(primaryColor)
            etLan.setText(
                AppConfig.updateServerUrl?.takeIf { it.isNotBlank() }
                    ?: AppUpdate.DEFAULT_LAN_URL
            )
            etGithub.setText(
                AppConfig.updateGitHubRepo?.takeIf { it.isNotBlank() }
                    ?: AppUpdate.DEFAULT_GITHUB_REPO
            )
            tvCurrentVersion.text = getString(
                R.string.update_current_summary,
                AppConst.appInfo.versionName,
                LocalConfig.onlineBookSourceVersion
            )
            tvAppLabel.text = getString(R.string.update_item_app)
            tvSourceLabel.text = getString(R.string.update_item_booksource)
            val useLan = AppConfig.updateChannel == AppUpdate.CHANNEL_LAN
            if (useLan) rbLan.isChecked = true else rbGithub.isChecked = true
            rgChannel.setOnCheckedChangeListener { _, checkedId ->
                applyChannel(checkedId == R.id.rb_lan)
            }
            applyChannel(useLan)
            btnCheck.setOnClickListener { checkUpdate() }
            btnUpdate.setOnClickListener { startUpdates() }
        }
    }

    private fun applyChannel(isLan: Boolean) {
        binding.run {
            tilLan.isVisible = isLan
            tvLanTip.isVisible = isLan
            tilGithub.isVisible = !isLan
            tvGithubTip.isVisible = !isLan
        }
        resetResult()
        AppConfig.updateChannel = if (isLan) AppUpdate.CHANNEL_LAN else AppUpdate.CHANNEL_GITHUB
    }

    private fun resetResult() {
        appManifest = null
        appNewer = false
        appFinished = false
        appErrorText = null
        sourceManifest = null
        sourceNewer = false
        sourceFinished = false
        sourceApplying = false
        sourceErrorText = null
        baseUrl = null
        checking = false
        updating = false
        pendingChecks = 0
        if (view == null) return
        binding.run {
            tvStatus.text = ""
            tvAppStatus.text = ""
            tvSourceStatus.text = ""
            tvLog.text = ""
            btnUpdate.isVisible = false
            btnUpdate.isEnabled = true
            btnCheck.isEnabled = true
            rbLan.isEnabled = true
            rbGithub.isEnabled = true
        }
    }

    /**
     * 读取当前通道并返回清单基址，地址不合法时给出提示并返回 null
     */
    private fun resolveTargetBaseUrl(): String? {
        return if (binding.rbLan.isChecked) {
            val lanUrl = AppUpdate.normalizeServerUrl(binding.etLan.text?.toString())
            if (lanUrl == null) {
                binding.tvStatus.text = getString(R.string.intranet_server_invalid)
                return null
            }
            AppConfig.updateServerUrl = lanUrl
            binding.etLan.setText(lanUrl)
            lanUrl
        } else {
            val repo = AppUpdate.normalizeGitHubRepo(binding.etGithub.text?.toString())
            if (repo == null) {
                binding.tvStatus.text = getString(R.string.github_repo_invalid)
                return null
            }
            AppConfig.updateGitHubRepo = repo
            binding.etGithub.setText(repo)
            AppUpdate.githubBaseUrl(repo)
        }
    }

    private fun checkUpdate() {
        if (checking || updating) return
        val baseUrl = resolveTargetBaseUrl() ?: return
        resetResult()
        this.baseUrl = baseUrl
        checking = true
        pendingChecks = 2
        binding.run {
            tvStatus.text = getString(R.string.intranet_checking)
            tvAppStatus.text = getString(R.string.update_checking_item)
            tvSourceStatus.text = getString(R.string.update_checking_item)
            btnCheck.isEnabled = false
            rbLan.isEnabled = false
            rbGithub.isEnabled = false
        }
        // 用视图生命周期而不是 Fragment 生命周期：视图销毁就取消请求，
        // 否则请求返回时 binding 已经不可用，会抛 Fragment View's LifecycleOwner 异常
        val scope = viewLifecycleOwner.lifecycleScope
        AppUpdate.check(scope, baseUrl)
            .onSuccess { manifest ->
                if (!isAdded || view == null) return@onSuccess
                appManifest = manifest
                appNewer = AppUpdate.isNewer(manifest)
                appErrorText = null
                appFinished = true
                render()
            }
            .onError { e ->
                if (!isAdded || view == null) return@onError
                appNewer = false
                appErrorText = getString(
                    R.string.update_check_failed,
                    e.localizedMessage ?: e.toString()
                )
                appFinished = true
                render()
            }
            .onFinally { onCheckFinished() }

        BookSourceUpdate.check(scope, baseUrl)
            .onSuccess { manifest ->
                if (!isAdded || view == null) return@onSuccess
                sourceManifest = manifest
                sourceNewer = BookSourceUpdate.isNewer(manifest)
                sourceErrorText = null
                sourceFinished = true
                render()
            }
            .onError { e ->
                if (!isAdded || view == null) return@onError
                sourceNewer = false
                sourceErrorText = getString(
                    R.string.update_check_failed,
                    e.localizedMessage ?: e.toString()
                )
                sourceFinished = true
                render()
            }
            .onFinally { onCheckFinished() }
    }

    private fun onCheckFinished() {
        if (pendingChecks > 0) pendingChecks--
        if (pendingChecks > 0) return
        checking = false
        if (!isAdded || view == null) return
        binding.btnCheck.isEnabled = true
        binding.rbLan.isEnabled = true
        binding.rbGithub.isEnabled = true
        render()
    }

    private fun render() {
        if (!isAdded || view == null) return
        renderAppRow()
        renderSourceRow()
        if (checking) return
        renderSummary()
    }

    private fun renderAppRow() {
        val text = when {
            !appFinished -> getString(R.string.update_checking_item)
            appErrorText != null -> appErrorText.orEmpty()
            appNewer -> {
                val manifest = appManifest
                val size = manifest?.size?.takeIf { it > 0L }?.let {
                    " · " + ConvertUtils.formatFileSize(it)
                } ?: ""
                getString(R.string.intranet_new_version) +
                        " ${manifest?.versionName.orEmpty()}$size"
            }
            else -> getString(R.string.intranet_latest_version) +
                    " ${AppConst.appInfo.versionName}"
        }
        binding.tvAppStatus.text = text
    }

    private fun renderSourceRow() {
        val text = when {
            sourceApplying -> getString(R.string.booksource_downloading)
            !sourceFinished -> getString(R.string.update_checking_item)
            sourceErrorText != null -> sourceErrorText.orEmpty()
            sourceNewer -> {
                val manifest = sourceManifest
                getString(R.string.booksource_new_version) +
                        " ${manifest?.version ?: 0} · ${manifest?.count ?: 0} " +
                        getString(R.string.booksource_unit)
            }
            else -> getString(R.string.booksource_latest_version) +
                    " ${LocalConfig.onlineBookSourceVersion}"
        }
        binding.tvSourceStatus.text = text
    }

    private fun renderSummary() {
        val logs = buildList {
            appManifest?.takeIf { it.updateLog.isNotBlank() }?.let {
                add(getString(R.string.update_item_app) to it.updateLog)
            }
            sourceManifest?.takeIf { it.updateLog.isNotBlank() }?.let {
                add(getString(R.string.update_item_booksource) to it.updateLog)
            }
        }
        binding.tvLog.text = if (logs.size == 1) {
            logs.first().second
        } else {
            logs.joinToString("\n\n") { "${it.first}\n${it.second}" }
        }
        val newerCount = (if (appNewer) 1 else 0) + (if (sourceNewer) 1 else 0)
        binding.tvStatus.text = when {
            newerCount > 0 -> getString(R.string.update_found_count, newerCount)
            appErrorText != null || sourceErrorText != null -> ""
            else -> getString(R.string.update_none_found)
        }
        val hasUpdate = appNewer || sourceNewer
        binding.btnUpdate.isVisible = hasUpdate
        binding.btnUpdate.isEnabled = hasUpdate && !updating
        binding.btnUpdate.text = when {
            appNewer && sourceNewer -> getString(R.string.update_all_items)
            appNewer -> getString(R.string.intranet_download_install)
            else -> getString(R.string.booksource_update_download)
        }
    }

    private fun startUpdates() {
        if (updating || checking) return
        val doApp = appNewer && appManifest != null
        val doSource = sourceNewer && sourceManifest != null
        if (!doApp && !doSource) return
        updating = true
        binding.run {
            btnCheck.isEnabled = false
            btnUpdate.isEnabled = false
            rbLan.isEnabled = false
            rbGithub.isEnabled = false
            tvStatus.text = getString(R.string.update_applying)
        }
        if (doSource) {
            applyBookSource(sourceManifest!!) {
                if (doApp) appManifest?.let { startAppDownload(it) }
            }
        } else {
            appManifest?.let { startAppDownload(it) }
            dismiss()
        }
    }

    private fun startAppDownload(manifest: AppUpdate.ReleaseManifest) {
        val base = baseUrl ?: return
        val url = AppUpdate.apkUrl(base, manifest)
        // apkName 来自网络清单，必须是纯文件名，防止路径穿越
        val rawName = manifest.apkName.ifBlank { "legado_${manifest.versionName}.apk" }
            .let { if (it.endsWith(".apk", ignoreCase = true)) it else "$it.apk" }
        val name = rawName.takeIf {
            it.matches(Regex("""[A-Za-z0-9._-]+\.apk$""", RegexOption.IGNORE_CASE))
        } ?: "legado_${manifest.versionName}.apk"
        Download.start(
            requireContext(),
            url,
            name,
            isAppUpdate = true,
            expectedSha256 = manifest.sha256
        )
        toastOnUi(R.string.download_start)
    }

    private fun applyBookSource(
        manifest: BookSourceUpdate.SourceManifest,
        afterSuccess: () -> Unit
    ) {
        val base = baseUrl ?: return
        sourceApplying = true
        sourceErrorText = null
        renderSourceRow()
        var useBuiltinSync = false
        var importKey: String? = null
        execute {
            val json = BookSourceUpdate.downloadJson(base, manifest)
            val entries = BuiltinSourceSync.parse(json)
            if (entries.isNotEmpty()) {
                // 带编号：按编号完全覆盖内置源，用户自己导入的源不碰
                useBuiltinSync = true
                BuiltinSourceSync.sync(entries)
            } else {
                // 老包无编号：注入缓存，交给现有导入对话框让用户勾选
                val sources = GSON.fromJsonArray<BookSource>(json).getOrThrow()
                val key = BookSourceUpdate.packageUrl(base, manifest)
                importKey = key
                RuleUpdate.cacheBookSourceMap[key] = sources
            }
        }.onSuccess {
            if (!isAdded || view == null) return@onSuccess
            // 下载与解析都成功后才推进版本戳；失败时保留旧值以便重试
            LocalConfig.onlineBookSourceVersion = manifest.version
            sourceApplying = false
            sourceNewer = false
            sourceErrorText = null
            renderSourceRow()
            if (useBuiltinSync) {
                toastOnUi(getString(R.string.booksource_synced))
                afterSuccess()
                dismiss()
            } else {
                // 先打开导入弹窗（用 activity 的 FragmentManager），再关闭自己，
                // 否则 dismiss 后 childFragmentManager 已不可用。
                val hostActivity = requireActivity()
                afterSuccess()
                if (hostActivity is AppCompatActivity) {
                    hostActivity.showDialogFragment(
                        ImportBookSourceDialog(importKey.orEmpty())
                    )
                } else {
                    showDialogFragment(
                        ImportBookSourceDialog(importKey.orEmpty())
                    )
                }
                dismiss()
            }
        }.onError { e ->
            if (!isAdded || view == null) return@onError
            updating = false
            sourceApplying = false
            sourceErrorText = getString(
                R.string.update_apply_failed,
                e.localizedMessage ?: e.toString()
            )
            binding.btnCheck.isEnabled = true
            binding.rbLan.isEnabled = true
            binding.rbGithub.isEnabled = true
            render()
        }
    }
}
