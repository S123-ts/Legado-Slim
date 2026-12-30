package io.legado.app.service

import android.app.Notification
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.lifecycle.lifecycleScope
import io.legado.app.R
import io.legado.app.base.BaseService
import io.legado.app.constant.AppConst
import io.legado.app.constant.EventBus
import io.legado.app.constant.IntentAction
import io.legado.app.constant.NotificationId
import io.legado.app.constant.Status
import io.legado.app.help.readerweb.ReaderWebServer
import io.legado.app.help.readerweb.ReaderWebState
import io.legado.app.ui.main.MainActivity
import io.legado.app.utils.activityPendingIntent
import io.legado.app.utils.observeEvent
import io.legado.app.utils.servicePendingIntent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import splitties.systemservices.notificationManager

/**
 * Web看书服务：在局域网内提供阅读页面与进度回写。
 */
class ReaderWebService : BaseService() {

    private var server: ReaderWebServer? = null
    private var startJob: Job? = null
    private var aloudHeartbeatJob: Job? = null
    private var idleMonitorJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        observeEvent<TtsProgress>(EventBus.TTS_PROGRESS) { progress ->
            if (progress.chapterIndex >= 0 && progress.chapterStart >= 0) {
                ReaderWebState.updateAloud(
                    progress.bookUrl,
                    progress.chapterIndex,
                    progress.chapterStart,
                )
            }
        }
        observeEvent<Int>(EventBus.ALOUD_STATE) { state ->
            when (state) {
                Status.PLAY -> ReaderWebState.setAloudPlaying(true)
                Status.PAUSE -> ReaderWebState.setAloudPlaying(false)
                Status.STOP -> ReaderWebState.clearAloud()
            }
        }
        startAloudHeartbeat()
        startIdleMonitor()
    }

    /**
     * 长段落播放时可能数十秒没有进度事件（在线 TTS 按页切点上报、无逐字回调引擎只报段/页首），
     * 而网页朗读游标 10s 无更新即视为过期并清高亮；播放中定时续期，暂停/停止不续期。
     */
    private fun startAloudHeartbeat() {
        aloudHeartbeatJob?.cancel()
        aloudHeartbeatJob = lifecycleScope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(3000L)
                if (BaseReadAloudService.isPlay()) {
                    // 只续期当前正在朗读的书，避免手机切到别的书后旧游标被心跳续命
                    ReaderWebState.touchAloud(bookUrl = BaseReadAloudService.currentSpeechBookUrl)
                }
            }
        }
    }

    /**
     * 超过 1 小时无局域网访问时自动关闭服务（每分钟检查一次）。
     */
    private fun startIdleMonitor() {
        idleMonitorJob?.cancel()
        idleMonitorJob = lifecycleScope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(60_000L)
                if (ReaderWebState.isIdleTimeout()) {
                    stopSelf()
                    break
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == IntentAction.stop) {
            stopSelf()
            return START_NOT_STICKY
        }
        val result = super.onStartCommand(intent, flags, startId)
        startServerIfNeeded()
        return result
    }

    private fun startServerIfNeeded() {
        if (server?.isRunning == true && ReaderWebState.isRunning) return
        if (startJob?.isActive == true) return
        ReaderWebState.markStarting()
        updateNotification()
        startJob = lifecycleScope.launch(Dispatchers.IO) {
            var newServer: ReaderWebServer? = null
            try {
                newServer = ReaderWebServer(applicationContext)
                newServer.start()
                if (!isActive) {
                    newServer.stop()
                    return@launch
                }
                server?.stop()
                server = newServer
                ReaderWebState.markRunning(newServer.port)
                updateNotification()
            } catch (e: Exception) {
                newServer?.stop()
                ReaderWebState.markFailed(e.localizedMessage ?: e.javaClass.simpleName)
                updateNotification()
                stopSelf()
            }
        }
    }

    override fun startForegroundNotification() {
        startForeground(NotificationId.ReaderWebService, buildNotification())
    }

    private fun updateNotification() {
        runCatching {
            notificationManager.notify(NotificationId.ReaderWebService, buildNotification())
        }
    }

    private fun buildNotification(): Notification {
        val text = when (ReaderWebState.status) {
            ReaderWebState.Status.RUNNING -> {
                ReaderWebState.urls().firstOrNull() ?: getString(R.string.reader_web_no_network)
            }

            ReaderWebState.Status.STARTING -> getString(R.string.reader_web_starting)
            ReaderWebState.Status.FAILED -> {
                getString(R.string.reader_web_failed, ReaderWebState.lastError.orEmpty())
            }

            ReaderWebState.Status.STOPPED -> getString(R.string.reader_web_stopped)
        }
        return NotificationCompat.Builder(this, AppConst.channelIdDownload)
            .setSmallIcon(R.drawable.ic_network_check)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentTitle(getString(R.string.reader_web))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(activityPendingIntent<MainActivity>("readerWebService"))
            .addAction(
                R.drawable.ic_stop_black_24dp,
                getString(R.string.stop),
                servicePendingIntent<ReaderWebService>(IntentAction.stop),
            )
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .build()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // 划掉最近任务后仍保持局域网阅读服务运行，不调用 BaseService 默认的 stopSelf
    }

    override fun onDestroy() {
        startJob?.cancel()
        startJob = null
        aloudHeartbeatJob?.cancel()
        aloudHeartbeatJob = null
        idleMonitorJob?.cancel()
        idleMonitorJob = null
        server?.stop()
        server = null
        if (ReaderWebState.status == ReaderWebState.Status.RUNNING ||
            ReaderWebState.status == ReaderWebState.Status.STARTING
        ) {
            ReaderWebState.markStopped()
        }
        super.onDestroy()
    }
}
