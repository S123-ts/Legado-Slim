@file:Suppress("DEPRECATION")

package io.legado.app.service

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.telephony.PhoneStateListener
import android.telephony.TelephonyManager
import androidx.annotation.CallSuper
import androidx.core.app.NotificationCompat
import androidx.lifecycle.lifecycleScope
import androidx.media.AudioFocusRequestCompat
import androidx.media.AudioManagerCompat
import io.legado.app.R
import io.legado.app.base.BaseService
import io.legado.app.constant.AppConst
import io.legado.app.constant.AppLog
import io.legado.app.constant.AppPattern
import io.legado.app.constant.EventBus
import io.legado.app.constant.IntentAction
import io.legado.app.constant.NotificationId
import io.legado.app.constant.PreferKey
import io.legado.app.constant.Status
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookSource
import io.legado.app.help.MediaHelp
import io.legado.app.help.book.BookHelp
import io.legado.app.help.book.ContentProcessor
import io.legado.app.help.book.isLocal
import io.legado.app.help.config.AppConfig
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.help.glide.ImageLoader
import io.legado.app.lib.permission.Permissions
import io.legado.app.lib.permission.PermissionsCompat
import io.legado.app.model.CacheBook
import io.legado.app.model.ReadAloud
import io.legado.app.model.ReadBook
import io.legado.app.receiver.MediaButtonReceiver
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.ui.book.read.page.entities.TextChapter
import io.legado.app.ui.book.read.page.provider.ChapterProvider
import io.legado.app.utils.LogUtils
import io.legado.app.utils.activityPendingIntent
import io.legado.app.utils.broadcastPendingIntent
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.observeEvent
import io.legado.app.utils.putPrefBoolean
import io.legado.app.utils.observeSharedPreferences
import io.legado.app.utils.postEvent
import io.legado.app.utils.toastOnUi
import java.text.BreakIterator
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.Dispatchers.Main
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import splitties.init.appCtx
import splitties.systemservices.audioManager
import splitties.systemservices.notificationManager
import splitties.systemservices.powerManager
import splitties.systemservices.telephonyManager
import splitties.systemservices.wifiManager

internal fun shouldRewindReadAloudToSentenceStart(
    rewindToSentenceStart: Boolean,
    toLast: Boolean
): Boolean = rewindToSentenceStart && !toLast

internal fun findReadAloudSentenceStart(text: String, visibleOffset: Int): Int {
    if (text.isEmpty()) return 0
    val limit = visibleOffset.coerceIn(0, text.length)
    val sentenceIterator = BreakIterator.getSentenceInstance().apply { setText(text) }
    val searchOffset = if (limit < text.length) limit + 1 else limit
    return sentenceIterator.preceding(searchOffset).coerceAtLeast(0)
}

/** 朗读进度落盘间隔(毫秒): 播放中按此间隔写一次, 避免进程被回收时丢失本节已听进度 */
internal const val SPEECH_PROGRESS_SAVE_INTERVAL_MS = 5000L

/**
 * 朗读进度是否该落盘(纯函数, 不依赖 Android API, 便于单测)。
 *
 * @param now 当前时刻, 调用方传 [SystemClock.elapsedRealtime] (单调时钟, 不受系统校时影响)
 * @param lastSaveAt 上次落盘时刻, 0 表示本次朗读还没落过盘
 */
internal fun shouldSaveSpeechProgress(
    now: Long,
    lastSaveAt: Long,
    interval: Long = SPEECH_PROGRESS_SAVE_INTERVAL_MS
): Boolean {
    // 从未落盘时立即写一次, 不必等满一个间隔
    if (lastSaveAt <= 0L) return true
    // 用差值比较: 时钟倒退(now < lastSaveAt)时差值为负, 自然不落盘
    return now - lastSaveAt >= interval
}

/** 无逐字回调时按语速估算每个字符的朗读耗时(毫秒)。 */
internal const val DEFAULT_SPEECH_MS_PER_CHAR = 250f

/** 媒体控件进度刷新间隔：逐字回调频率高，不能每个回调都重建 PlaybackState。 */
internal const val MEDIA_PROGRESS_UPDATE_INTERVAL_MS = 1000L

/** 可见页切章后，等待排版回调重建朗读会话的宽限时间；超时则服务自行取章。 */
internal const val CHAPTER_SWITCH_FALLBACK_DELAY_MS = 1200L

internal fun estimatedSpeechDurationMs(chapterLength: Int, msPerChar: Float): Long =
    (chapterLength.coerceAtLeast(0) * msPerChar.coerceAtLeast(1f)).toLong()
        .coerceAtLeast(1000L)

internal fun estimatedSpeechPositionMs(position: Int, msPerChar: Float): Long =
    (position.coerceAtLeast(0) * msPerChar.coerceAtLeast(1f)).toLong().coerceAtLeast(0L)

internal fun shouldUpdateMediaProgress(
    now: Long,
    last: Long,
    interval: Long = MEDIA_PROGRESS_UPDATE_INTERVAL_MS,
): Boolean {
    if (last <= 0L) return true
    return now - last >= interval
}

/**
 * 朗读进度事件负载：书号 + 章内字符偏移 + 偏移所属的章节索引。
 * 章节索引不可省：接收方（阅读页）用它判断该偏移能否套到当前显示的章节上，
 * 缺了它跨章瞬间会把新章偏移标到旧章正文。
 */
data class TtsProgress(
    val bookUrl: String,
    val chapterStart: Int,
    val chapterIndex: Int = -1,
    /** 该位置由无逐字回调引擎按语速估算而来，仅用于视觉，不应写入阅读进度。 */
    val estimated: Boolean = false,
)

abstract class BaseReadAloudService : BaseService(),
    AudioManager.OnAudioFocusChangeListener {

    companion object {
        @JvmStatic
        var isRun = false
            private set

        @JvmStatic
        var pause = true
            private set

        @JvmStatic
        var timeMinute: Int = 0
            private set

        @JvmStatic
        var chapterToStop: Int = 0
            private set

        fun isPlay(): Boolean {
            return isRun && !pause
        }

        private const val TAG = "BaseReadAloudService"
        private val speechFollowState = SpeechFollowState()

        /** 当前朗读所在章节索引(朗读游标),脱离跟随后与显示章节可能不同; -1 表示无 */
        @JvmStatic
        @Volatile
        var readAloudChapterIndex: Int = -1
            private set

        /** 当前朗读位置在章内的字符偏移(朗读游标); -1 表示无。由 upTtsProgress 持续更新, 进程内存活。 */
        @JvmStatic
        @Volatile
        var readAloudChapterStart: Int = -1
            private set

        @Volatile
        private var speechBook: Book? = null

        @Volatile
        private var speechBookUrl: String? = null

        @Volatile
        private var speechBookTtsEngine: String? = null

        internal val isSpeechBookActive: Boolean
            get() = speechBookUrl != null

        internal val speechTtsEngine: String?
            get() = speechBookTtsEngine

        @JvmStatic
        fun updateSpeechBookTtsEngine(ttsEngine: String?) {
            val book = speechBook ?: return
            book.setTtsEngine(ttsEngine)
            speechBookTtsEngine = ttsEngine
            appDb.bookDao.updateTtsEngine(book.bookUrl, ttsEngine)
        }

        @JvmStatic
        fun isSpeechBookVisible(): Boolean {
            val bookUrl = speechBookUrl ?: return false
            return ReadBook.book?.bookUrl == bookUrl &&
                ReadBook.curTextChapter?.chapter?.bookUrl == bookUrl
        }

        @JvmStatic
        @Volatile
        var speechBookName: String? = null
            private set

        /** 朗读书的封面，供悬浮球/朗读条显示书的首页图片 */
        @JvmStatic
        val speechBookCover: String?
            get() = speechBook?.getDisplayCover()

        /** 当前朗读书籍地址；全局球点封面返回书籍时使用。 */
        @JvmStatic
        val currentSpeechBookUrl: String?
            get() = speechBookUrl

        @JvmStatic
        @Volatile
        var speechChapterTitle: String? = null
            private set

        @JvmStatic
        internal fun updateSpeechMetadata(bookName: String?, chapterTitle: String?) {
            speechBookName = bookName
            speechChapterTitle = chapterTitle
        }

        @JvmStatic
        internal fun clearSpeechMetadata() {
            speechBook = null
            speechBookUrl = null
            speechBookTtsEngine = null
            speechBookName = null
            speechChapterTitle = null
        }

        @JvmStatic
        val followReadAloudPosition: Boolean
            get() = speechFollowState.followReadAloudPosition

        @JvmStatic
        fun detachReadAloudFollow() {
            speechFollowState.detachForManualNavigation()
            postEvent(EventBus.READ_ALOUD_FOLLOW, speechFollowState.followReadAloudPosition)
        }

        @JvmStatic
        fun restoreReadAloudFollow() {
            speechFollowState.restoreForNewSpeechSession()
            postEvent(EventBus.READ_ALOUD_FOLLOW, speechFollowState.followReadAloudPosition)
        }

        @JvmStatic
        fun shouldSyncSpeechNavigation(): Boolean {
            return speechFollowState.shouldSyncSpeechNavigation()
        }

        @JvmStatic
        internal fun updateReadAloudChapterIndex(index: Int) {
            readAloudChapterIndex = index
        }

        @JvmStatic
        fun shouldApplySpeechProgressToVisibleReader(isSpeechPlaying: Boolean): Boolean {
            return speechFollowState.shouldApplySpeechProgressToVisibleReader(isSpeechPlaying)
        }

        @JvmStatic
        fun nextChapterDecision(
            hasNextSpeechChapter: Boolean,
            visibleSyncMoved: Boolean
        ): SpeechFollowState.NextChapterDecision {
            return speechFollowState.nextChapterDecision(
                hasNextSpeechChapter = hasNextSpeechChapter,
                visibleSyncMoved = visibleSyncMoved
            )
        }
    }

    private val useWakeLock = appCtx.getPrefBoolean(PreferKey.readAloudWakeLock, false)
    private val wakeLock by lazy {
        powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "legado:ReadAloudService")
            .apply {
                this.setReferenceCounted(false)
            }
    }
    private val wifiLock by lazy {
        @Suppress("DEPRECATION")
        wifiManager?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "legado:AudioPlayService")
            ?.apply {
                setReferenceCounted(false)
            }
    }
    private val mFocusRequest: AudioFocusRequestCompat by lazy {
        MediaHelp.buildAudioFocusRequestCompat(this)
    }
    private val mediaSessionCompat by lazy {
        MediaSessionCompat(this, "readAloud")
    }
    private val phoneStateListener by lazy {
        ReadAloudPhoneStateListener()
    }
    internal var contentList = emptyList<String>()
    internal var nowSpeak: Int = 0
    internal var readAloudNumber: Int = 0
    internal var textChapter: TextChapter? = null
    internal var pageIndex = 0
    private var needResumeOnAudioFocusGain = false
    private var needResumeOnCallStateIdle = false
    private var registeredPhoneStateListener = false
    /** 上次落盘时刻; 在 TTS 回调线程写、主线程(pause/onDestroy)也写, 故用 @Volatile */
    @Volatile
    private var lastProgressSaveAt = 0L
    /** 媒体控件进度上次刷新时刻；同样会被朗读回调线程与主线程访问。 */
    @Volatile
    private var lastMediaProgressAt = 0L
    private val chapterStopTimer = ChapterStopTimer()
    private var dsJob: Job? = null
    private var readAloudJob: Coroutine<*>? = null
    private val readAloudGeneration = AtomicLong()
    private var upNotificationJob: Coroutine<*>? = null
    private var cover: Bitmap =
        BitmapFactory.decodeResource(appCtx.resources, R.drawable.icon_read_book)
    var pageChanged = false
    private var toLast = false
    var paragraphStartPos = 0
    var readAloudByPage = false
        private set

    private var speechBookSource: BookSource? = null
    private var speechChapterSize: Int = 0
    /** 最近一次真实逐字/段回调的位置（估算推进不写）；落盘优先用它，见 [saveSpeechProgress] */
    @Volatile
    private var realTtsProgress = -1
    /** 本会话是否收到过真实回调；无逐字回调的引擎保持 false，退回用估算游标落盘 */
    @Volatile
    private var hasRealTtsProgress = false

    private data class PreparedReadAloud(
        val textChapter: TextChapter,
        val pageIndex: Int,
        val readAloudNumber: Int,
        val readAloudByPage: Boolean,
        val contentList: List<String>,
        val nowSpeak: Int,
        val readAloudChapterStart: Int,
        val paragraphStartPos: Int,
        val consumedToLast: Boolean
    )

    private val broadcastReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (AudioManager.ACTION_AUDIO_BECOMING_NOISY == intent.action) {
                pauseReadAloud()
            }
        }
    }

    @SuppressLint("WakelockTimeout")
    override fun onCreate() {
        super.onCreate()
        isRun = true
        pause = false
        chapterStopTimer.clear()
        chapterToStop = 0
        restoreReadAloudFollow()
        observeLiveBus()
        initMediaSession()
        initBroadcastReceiver()
        initPhoneStateListener()
        upMediaSessionPlaybackState(PlaybackStateCompat.STATE_PLAYING)
        setTimer(AppConfig.ttsTimer)
        if (AppConfig.ttsTimer > 0) {
            toastOnUi("朗读定时 ${AppConfig.ttsTimer} 分钟")
        }
        execute {
            val book = ReadBook.book
            ImageLoader
                .loadBitmap(
                    this@BaseReadAloudService,
                    book?.getDisplayCover(),
                    book?.getCoverSourceOrigin(),
                )
                .submit()
                .get()
        }.onSuccess {
            if (it.width > 16 && it.height > 16) {
                cover = it
                upReadAloudNotification()
            }
        }
    }

    fun observeLiveBus() {
        observeEvent<Bundle>(EventBus.READ_ALOUD_PLAY) {
            val play = it.getBoolean("play")
            val pageIndex = it.getInt("pageIndex")
            val startPos = it.getInt("startPos")
            val rewindToSentenceStart = it.getBoolean("rewindToSentenceStart")
            newReadAloud(play, pageIndex, startPos, rewindToSentenceStart)
        }
        observeSharedPreferences { _, key ->
            when (key) {
                PreferKey.ignoreAudioFocus,
                PreferKey.pauseReadAloudWhilePhoneCalls -> {
                    initPhoneStateListener()
                }
            }
        }
    }

    override fun onDestroy() {
        readAloudGeneration.incrementAndGet()
        readAloudJob?.cancel()
        saveSpeechProgress()
        super.onDestroy()
        restoreReadAloudFollow()
        updateReadAloudChapterIndex(-1)
        readAloudChapterStart = -1
        if (useWakeLock) {
            wakeLock.release()
            wifiLock?.release()
        }
        isRun = false
        pause = true
        speechBook = null
        speechBookSource = null
        speechChapterSize = 0
        clearSpeechMetadata()
        timeMinute = 0
        chapterStopTimer.clear()
        chapterToStop = 0
        postEvent(EventBus.READ_ALOUD_DS, 0)
        postEvent(EventBus.READ_ALOUD_CHAPTER_STOP, 0)
        abandonFocus()
        unregisterReceiver(broadcastReceiver)
        postEvent(EventBus.ALOUD_STATE, Status.STOP)
        notificationManager.cancel(NotificationId.ReadAloudService)
        upMediaSessionPlaybackState(PlaybackStateCompat.STATE_STOPPED)
        mediaSessionCompat.release()
        unregisterPhoneStateListener(phoneStateListener)
        upNotificationJob?.invokeOnCompletion {
            notificationManager.cancel(NotificationId.ReadAloudService)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) {
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        when (intent.action) {
            IntentAction.play -> newReadAloud(
                intent.getBooleanExtra("play", true),
                intent.getIntExtra("pageIndex", ReadBook.durPageIndex),
                intent.getIntExtra("startPos", 0),
                intent.getBooleanExtra("rewindToSentenceStart", false)
            )

            IntentAction.pause -> pauseReadAloud()
            IntentAction.resume -> resumeReadAloud()
            IntentAction.upTtsSpeechRate -> upSpeechRate(true)
            IntentAction.prevParagraph -> prevP()
            IntentAction.nextParagraph -> nextP()
            IntentAction.prev -> prevChapter()
            IntentAction.next -> nextChapter()
            IntentAction.addTimer -> addTimer()
            IntentAction.setTimer -> setTimer(intent.getIntExtra("minute", 0))
            IntentAction.setChapterStop -> setChapterStop(intent.getIntExtra("count", 0))
            IntentAction.stop -> stopSelf()
        }
        super.onStartCommand(intent, flags, startId)
        return START_NOT_STICKY
    }

    private fun newReadAloud(
        play: Boolean,
        pageIndex: Int,
        startPos: Int,
        rewindToSentenceStart: Boolean
    ) {
        val toLast = this@BaseReadAloudService.toLast
        val book = ReadBook.book ?: return
        val bookSource = ReadBook.bookSource
        val textChapter = ReadBook.curTextChapter ?: return
        if (!textChapter.isCompleted || textChapter.chapter.bookUrl != book.bookUrl) return
        val chapterSize = ReadBook.simulatedChapterSize.coerceAtLeast(textChapter.chaptersSize)
        readAloudJob?.cancel()
        val generation = readAloudGeneration.incrementAndGet()
        playStop()
        restoreReadAloudFollow()
        speechBook = book
        speechBookSource = bookSource
        speechChapterSize = chapterSize
        speechBookUrl = book.bookUrl
        speechBookTtsEngine = book.getTtsEngine()
        updateSpeechMetadata(book.name, textChapter.title)
        // 新一次朗读：把用户之前关闭的全局悬浮球恢复显示
        appCtx.putPrefBoolean(PreferKey.globalReadAloudBallHidden, false)
        readAloudJob = execute(executeContext = IO) {
            val readAloudByPage = getPrefBoolean(PreferKey.readAloudByPage)
            val contentList = textChapter.getNeedReadAloud(0, readAloudByPage, 0)
                .split("\n")
                .filter { it.isNotEmpty() }
            var readAloudNumber = textChapter.getReadLength(pageIndex) + startPos
            if (shouldRewindReadAloudToSentenceStart(rewindToSentenceStart, toLast)) {
                val paragraphIndex = textChapter.getParagraphNum(readAloudNumber + 1, false) - 1
                val paragraph = textChapter.paragraphs[paragraphIndex]
                val sentenceStart = findReadAloudSentenceStart(
                    paragraph.text, readAloudNumber - paragraph.chapterPosition
                )
                readAloudNumber = paragraph.chapterPosition + sentenceStart
            }
            if (toLast) readAloudNumber = textChapter.getLastParagraphPosition()
            val nowSpeak = textChapter.getParagraphNum(readAloudNumber + 1, readAloudByPage) - 1
            val pos = readAloudNumber - textChapter.getParagraphs(readAloudByPage)[nowSpeak].chapterPosition
            val prepared = PreparedReadAloud(
                textChapter = textChapter,
                pageIndex = textChapter.getPageIndexByCharIndex(readAloudNumber),
                readAloudNumber = readAloudNumber,
                readAloudByPage = readAloudByPage,
                contentList = contentList,
                nowSpeak = nowSpeak,
                readAloudChapterStart = readAloudNumber,
                paragraphStartPos = pos,
                consumedToLast = toLast
            )
            ensureActive()
            withContext(Main.immediate) {
                if (generation != readAloudGeneration.get()) return@withContext
                this@BaseReadAloudService.pageIndex = prepared.pageIndex
                this@BaseReadAloudService.textChapter = prepared.textChapter
                this@BaseReadAloudService.readAloudNumber = prepared.readAloudNumber
                this@BaseReadAloudService.readAloudByPage = prepared.readAloudByPage
                this@BaseReadAloudService.contentList = prepared.contentList
                this@BaseReadAloudService.nowSpeak = prepared.nowSpeak
                updateReadAloudChapterIndex(prepared.textChapter.chapter.index)
                BaseReadAloudService.readAloudChapterStart = prepared.readAloudChapterStart
                this@BaseReadAloudService.paragraphStartPos = prepared.paragraphStartPos
                if (prepared.consumedToLast) this@BaseReadAloudService.toLast = false
                if (play) play() else pageChanged = true
            }
        }.onError(Main) {
            if (it !is CancellationException && generation == readAloudGeneration.get()) {
                AppLog.put("启动朗读出错\n${it.localizedMessage}", it, true)
            }
        }
    }

    @SuppressLint("WakelockTimeout")
    open fun play() {
        // 真正开始/恢复播放时恢复用户之前关闭的全局悬浮球；覆盖通知栏「继续播放」等不经 speakBook 的路径
        appCtx.putPrefBoolean(PreferKey.globalReadAloudBallHidden, false)
        if (useWakeLock) {
            wakeLock.acquire()
            wifiLock?.acquire()
        }
        isRun = true
        pause = false
        needResumeOnAudioFocusGain = false
        needResumeOnCallStateIdle = false
        upReadAloudNotification()
        upMediaSessionPlaybackState(PlaybackStateCompat.STATE_PLAYING)
        postEvent(EventBus.ALOUD_STATE, Status.PLAY)
    }

    abstract fun playStop()

    @CallSuper
    open fun pauseReadAloud(abandonFocus: Boolean = true) {
        if (useWakeLock) {
            wakeLock.release()
            wifiLock?.release()
        }
        pause = true
        if (abandonFocus) {
            abandonFocus()
        }
        upReadAloudNotification()
        upMediaSessionPlaybackState(PlaybackStateCompat.STATE_PAUSED)
        postEvent(EventBus.ALOUD_STATE, Status.PAUSE)
        saveSpeechProgress()
        doDs()
    }

    @SuppressLint("WakelockTimeout")
    @CallSuper
    open fun resumeReadAloud() {
        // 暂停时已释放音频焦点，恢复必须重新申请；失败时 requestFocus 已回到暂停态
        if (!requestFocus()) return
        resumeReadAloudInternal()
    }

    private fun resumeReadAloudInternal() {
        // 从通知栏「继续播放」恢复时不经过 play()/speakBook()，这里同样清除隐藏标记
        appCtx.putPrefBoolean(PreferKey.globalReadAloudBallHidden, false)
        markResumedInternal()
        postEvent(EventBus.ALOUD_STATE, Status.PLAY)
    }

    /** 只恢复播放状态与通知，不广播 PLAY；PLAY 由调用方的 play() 在正文就绪后统一发出 */
    private fun markResumedInternal() {
        pause = false
        needResumeOnAudioFocusGain = false
        needResumeOnCallStateIdle = false
        upReadAloudNotification()
        upMediaSessionPlaybackState(PlaybackStateCompat.STATE_PLAYING)
    }

    abstract fun upSpeechRate(reset: Boolean = false)

    /** 媒体控件估算进度用的单字耗时；有实测速度的引擎可覆盖。 */
    protected open val mediaMsPerChar: Float
        get() = DEFAULT_SPEECH_MS_PER_CHAR /
            (((AppConfig.speechRatePlay + 5) / 10f).coerceAtLeast(0.1f))

    /** 媒体控件显示的本节时长；朗读没有音频时长，按正文长度估算。 */
    protected open fun mediaDurationMs(): Long =
        textChapter?.lastReadLength?.let { estimatedSpeechDurationMs(it, mediaMsPerChar) } ?: 0L

    /** 章内字符位置换算成媒体控件可显示的毫秒位置。 */
    protected open fun mediaPositionMs(position: Int): Long =
        estimatedSpeechPositionMs(position, mediaMsPerChar)

    /**
     * @param estimated 无逐字回调引擎按语速估算的位置，只驱动视觉，不落盘。
     * @param trackReal 是否视为真实回调位置（内部定位如载入新章时传 false，避免把章节起点记为真实进度）
     */
    fun upTtsProgress(progress: Int, estimated: Boolean = false, trackReal: Boolean = true) {
        if (!estimated && trackReal) {
            realTtsProgress = progress
            hasRealTtsProgress = true
        }
        readAloudChapterStart = progress
        val bookUrl = speechBook?.bookUrl ?: return
        // 播放中按间隔落盘；用 elapsedRealtime 而非墙钟，系统校时不会让节流失效。
        if (!estimated &&
            shouldSaveSpeechProgress(SystemClock.elapsedRealtime(), lastProgressSaveAt)
        ) {
            saveSpeechProgress()
        }
        postEvent(
            EventBus.TTS_PROGRESS,
            TtsProgress(
                bookUrl = bookUrl,
                chapterStart = progress,
                chapterIndex = textChapter?.chapter?.index ?: -1,
                estimated = estimated,
            )
        )
        val now = SystemClock.elapsedRealtime()
        if (shouldUpdateMediaProgress(now, lastMediaProgressAt)) {
            lastMediaProgressAt = now
            upMediaSessionPlaybackState(
                if (pause) PlaybackStateCompat.STATE_PAUSED else PlaybackStateCompat.STATE_PLAYING,
            )
        }
    }

    private fun prevP() {
        detachReadAloudFollowIfNeeded()
        if (nowSpeak > 0) {
            playStop()
            do {
                nowSpeak--
                readAloudNumber -= contentList[nowSpeak].length + 1 + paragraphStartPos
                paragraphStartPos = 0
            } while (contentList[nowSpeak].matches(AppPattern.notReadAloudRegex))
            textChapter?.let {
                if (readAloudByPage) {
                    val paragraphs = it.getParagraphs(true)
                    if (!paragraphs[nowSpeak].isParagraphEnd) readAloudNumber++
                }
                if (readAloudNumber < it.getReadLength(pageIndex)) {
                    pageIndex--
                    if (isSpeechBookVisible()) {
                        ReadBook.moveToPrevPage(syncReadAloudFollow = true)
                    }
                }
            }
            upTtsProgress(readAloudNumber)
            play()
        } else {
            toLast = true
            if (isSpeechBookVisible()) {
                ReadBook.moveToPrevChapter(true, syncReadAloudFollow = true)
            } else {
                val previousIndex = speechChapterIndex() - 1
                if (previousIndex < 0) {
                    toLast = false
                } else {
                    loadSpeechChapterOnly(previousIndex, startAtEnd = true)
                }
            }
        }
    }

    private fun nextP() {
        detachReadAloudFollowIfNeeded()
        if (nowSpeak < contentList.size - 1) {
            playStop()
            readAloudNumber += contentList[nowSpeak].length.plus(1) - paragraphStartPos
            paragraphStartPos = 0
            nowSpeak++
            textChapter?.let {
                if (readAloudByPage) {
                    val paragraphs = it.getParagraphs(true)
                    if (!paragraphs[nowSpeak].isParagraphEnd) readAloudNumber--
                }
                if (pageIndex + 1 < it.pageSize
                    && readAloudNumber >= it.getReadLength(pageIndex + 1)
                ) {
                    pageIndex++
                    // 手动翻页后停止自动翻页，只推进朗读页游标
                    if (isSpeechBookVisible() && shouldSyncSpeechNavigation()) {
                        ReadBook.moveToNextPage(syncReadAloudFollow = true)
                    }
                }
            }
            upTtsProgress(readAloudNumber)
            play()
        } else {
            nextChapter()
        }
    }

    private fun setTimer(minute: Int) {
        timeMinute = minute.coerceIn(0, 180)
        chapterStopTimer.clear()
        chapterToStop = 0
        postEvent(EventBus.READ_ALOUD_CHAPTER_STOP, 0)
        doDs()
    }

    private fun addTimer() {
        val next = nextSleepTimerIncrement(
            timeMinute, chapterToStop, AppConfig.sleepTimerPreferChapter
        )
        if (next.chapter > 0) setChapterStop(next.chapter) else setTimer(next.minute)
    }

    private fun setChapterStop(count: Int) {
        chapterToStop = chapterStopTimer.set(count)
        timeMinute = 0
        dsJob?.cancel()
        postEvent(EventBus.READ_ALOUD_DS, 0)
        postEvent(EventBus.READ_ALOUD_CHAPTER_STOP, chapterToStop)
        upReadAloudNotification()
    }

    @Synchronized
    private fun doDs() {
        postEvent(EventBus.READ_ALOUD_DS, timeMinute)
        upReadAloudNotification()
        dsJob?.cancel()
        if (timeMinute <= 0) return
        dsJob = lifecycleScope.launch {
            while (isActive) {
                delay(60000)
                if (!pause) {
                    if (timeMinute >= 0) {
                        timeMinute--
                    }
                    if (timeMinute == 0) {
                        ReadAloud.stop(this@BaseReadAloudService)
                        postEvent(EventBus.READ_ALOUD_DS, timeMinute)
                        break
                    }
                }
                postEvent(EventBus.READ_ALOUD_DS, timeMinute)
                upReadAloudNotification()
            }
        }
    }

    /** 申请音频焦点；失败时暂停朗读并提示。 */
    fun requestFocus(): Boolean {
        if (AppConfig.ignoreAudioFocus) {
            return true
        }
        val requestFocus = MediaHelp.requestFocus(mFocusRequest)
        if (!requestFocus) {
            pauseReadAloud(false)
            toastOnUi("未获取到音频焦点")
        }
        return requestFocus
    }

    private fun abandonFocus() {
        AudioManagerCompat.abandonAudioFocusRequest(audioManager, mFocusRequest)
    }

    private fun upMediaSessionPlaybackState(state: Int) {
        mediaSessionCompat.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setActions(MediaHelp.MEDIA_SESSION_ACTIONS)
                .setState(state, mediaPositionMs(readAloudChapterStart.coerceAtLeast(0)), 1f)
                // 为系统媒体控件添加定时按钮
                .addCustomAction(
                    "ACTION_ADD_TIMER",
                    getString(R.string.set_timer),
                    R.drawable.ic_time_add_24dp
                )
                .build()
        )
    }

    @SuppressLint("UnspecifiedImmutableFlag")
    private fun initMediaSession() {
        mediaSessionCompat.setFlags(
            MediaSessionCompat.FLAG_HANDLES_MEDIA_BUTTONS or
                    MediaSessionCompat.FLAG_HANDLES_TRANSPORT_CONTROLS
        )
        mediaSessionCompat.setCallback(object : MediaSessionCompat.Callback() {
            override fun onPlay() {
                resumeReadAloud()
            }

            override fun onPause() {
                pauseReadAloud()
            }

            override fun onSeekTo(pos: Long) {
                val chapter = textChapter ?: return
                val chapterLength = chapter.lastReadLength
                val duration = mediaDurationMs()
                if (chapterLength <= 0 || duration <= 0L) return
                val target = (pos * chapterLength / duration).toInt().coerceIn(0, chapterLength)
                val pageIndex = chapter.getPageIndexByCharIndex(target).coerceAtLeast(0)
                val startPos = (target - chapter.getReadLength(pageIndex)).coerceAtLeast(0)
                ReadAloud.play(
                    this@BaseReadAloudService,
                    play = !pause,
                    pageIndex = pageIndex,
                    startPos = startPos,
                )
            }

            override fun onSkipToNext() {
                if (getPrefBoolean("mediaButtonPerNext", false)) {
                    nextChapter()
                } else {
                    nextP()
                }
            }

            override fun onSkipToPrevious() {
                if (getPrefBoolean("mediaButtonPerNext", false)) {
                    prevChapter()
                } else {
                    prevP()
                }
            }

            override fun onStop() {
                stopSelf()
            }

            override fun onCustomAction(action: String, extras: Bundle?) {
                if (action == "ACTION_ADD_TIMER") addTimer()
            }

            override fun onMediaButtonEvent(mediaButtonEvent: Intent): Boolean {
                return MediaButtonReceiver.handleIntent(
                    this@BaseReadAloudService, mediaButtonEvent
                )
            }
        })
        mediaSessionCompat.setMediaButtonReceiver(
            broadcastPendingIntent<MediaButtonReceiver>(Intent.ACTION_MEDIA_BUTTON)
        )
        mediaSessionCompat.isActive = true
    }

    private fun upMediaMetadata() {
        var nTitle: String = when {
            pause -> getString(R.string.read_aloud_pause)
            chapterToStop > 0 -> getString(R.string.read_aloud_timer_chapter, chapterToStop)
            timeMinute > 0 -> getString(
                R.string.read_aloud_timer,
                timeMinute
            )

            else -> getString(R.string.read_aloud_t)
        }
        nTitle += ": ${speechBook?.name ?: ReadBook.book?.name}"
        val metadata = MediaMetadataCompat.Builder()
            .putBitmap(MediaMetadataCompat.METADATA_KEY_ART, cover)
            .putText(MediaMetadataCompat.METADATA_KEY_TITLE, textChapter?.chapter?.title ?: "null")
            .putText(MediaMetadataCompat.METADATA_KEY_ARTIST, nTitle)
            .putText(MediaMetadataCompat.METADATA_KEY_ALBUM, speechBook?.author ?: ReadBook.book?.author ?: "null")
            .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, mediaDurationMs())
            .build()
        mediaSessionCompat.setMetadata(metadata)
    }

    private fun initBroadcastReceiver() {
        val intentFilter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        registerReceiver(broadcastReceiver, intentFilter)
    }

    override fun onAudioFocusChange(focusChange: Int) {
        if (AppConfig.ignoreAudioFocus) {
            AppLog.put("忽略音频焦点处理(TTS)")
            return
        }
        when (focusChange) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                if (needResumeOnAudioFocusGain) {
                    AppLog.put("音频焦点获得,继续朗读")
                    resumeReadAloud()
                } else {
                    AppLog.put("音频焦点获得")
                }
            }

            AudioManager.AUDIOFOCUS_LOSS -> {
                AppLog.put("音频焦点丢失,暂停朗读")
                pauseReadAloud()
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                AppLog.put("音频焦点暂时丢失并会很快再次获得,暂停朗读")
                if (!pause) {
                    needResumeOnAudioFocusGain = true
                    pauseReadAloud(false)
                }
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                // 短暂丢焦：其他应用只想压低本应用音量（如提示音），不处理
                AppLog.put("音频焦点短暂丢失,不做处理")
            }
        }
    }

    private fun upReadAloudNotification() {
        upNotificationJob = execute {
            try {
                upMediaMetadata()
                val notification = createNotification()
                notificationManager.notify(NotificationId.ReadAloudService, notification.build())
            } catch (e: Exception) {
                AppLog.put("创建朗读通知出错,${e.localizedMessage}", e, true)
            }
        }
    }

    private fun createNotification(): NotificationCompat.Builder {
        var nTitle: String = when {
            pause -> getString(R.string.read_aloud_pause)
            chapterToStop > 0 -> getString(R.string.read_aloud_timer_chapter, chapterToStop)
            timeMinute > 0 -> getString(
                R.string.read_aloud_timer,
                timeMinute
            )

            else -> getString(R.string.read_aloud_t)
        }
        nTitle += ": ${speechBook?.name ?: ReadBook.book?.name}"
        var nSubtitle = textChapter?.chapter?.title ?: ReadBook.curTextChapter?.title
        if (nSubtitle.isNullOrBlank())
            nSubtitle = getString(R.string.read_aloud_s)
        val builder = NotificationCompat
            .Builder(this, AppConst.channelIdReadAloud)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setSmallIcon(R.drawable.ic_volume_up)
            .setSubText(getString(R.string.read_aloud))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentTitle(nTitle)
            .setContentText(nSubtitle)
            .setContentIntent(
                activityPendingIntent<ReadBookActivity>("activity")
            )
            .setVibrate(null)
            .setSound(null)
            .setLights(0, 0, 0)
        builder.setLargeIcon(cover)
        // 按钮定义：上一章、播放、停止、下一章、定时
        builder.addAction(
            R.drawable.ic_skip_previous,
            getString(R.string.previous_chapter),
            aloudServicePendingIntent(IntentAction.prev)
        )
        if (pause) {
            builder.addAction(
                R.drawable.ic_play_24dp,
                getString(R.string.resume),
                aloudServicePendingIntent(IntentAction.resume)
            )
        } else {
            builder.addAction(
                R.drawable.ic_pause_24dp,
                getString(R.string.pause),
                aloudServicePendingIntent(IntentAction.pause)
            )
        }
        builder.addAction(
            R.drawable.ic_skip_next,
            getString(R.string.next_chapter),
            aloudServicePendingIntent(IntentAction.next)
        )
        builder.addAction(
            R.drawable.ic_stop_black_24dp,
            getString(R.string.stop),
            aloudServicePendingIntent(IntentAction.stop)
        )
        builder.addAction(
            R.drawable.ic_time_add_24dp,
            getString(R.string.set_timer),
            aloudServicePendingIntent(IntentAction.addTimer)
        )
        val duration = mediaDurationMs()
        if (duration > 0L) {
            val max = duration.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            val position = mediaPositionMs(readAloudChapterStart.coerceAtLeast(0))
                .coerceIn(0L, duration).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            builder.setProgress(max, position, false)
        }
        builder.setStyle(androidx.media.app.NotificationCompat.MediaStyle()
            .setShowActionsInCompactView(0, 1, 2)
            .setMediaSession(mediaSessionCompat.sessionToken)
        )
        return builder
    }

    override fun startForegroundNotification() {
        execute {
            try {
                upMediaMetadata()
                val notification = createNotification()
                startForeground(NotificationId.ReadAloudService, notification.build())
            } catch (e: Exception) {
                AppLog.put("创建朗读通知出错,${e.localizedMessage}", e, true)
                //创建通知出错不结束服务就会崩溃,服务必须绑定通知
                stopSelf()
            }
        }
    }

    abstract fun aloudServicePendingIntent(actionStr: String): PendingIntent?

    open fun prevChapter() {
        toLast = false
        resumeReadAloudInternal()
        val targetIndex = speechChapterIndex() - 1
        if (shouldSyncSpeechNavigation() && isSpeechBookVisible()) {
            val moved = ReadBook.moveToPrevChapter(true, toLast = false, syncReadAloudFollow = true)
            if (moved) ensureSpeechChapterSwitch(targetIndex)
        } else {
            detachReadAloudFollowIfNeeded()
            loadSpeechChapterOnly(targetIndex)
        }
    }

    open fun nextChapter(auto: Boolean = false) {
        val isSameBook = isSpeechBookVisible()
        if (isSameBook) ReadBook.upReadTime()
        if (auto) {
            chapterStopTimer.onChapterCompleted()?.let { stopResult ->
                chapterToStop = stopResult.remaining
                postEvent(EventBus.READ_ALOUD_CHAPTER_STOP, chapterToStop)
                if (stopResult.shouldStop) {
                    stopSelf()
                    return
                }
                upReadAloudNotification()
            }
        }
        AppLog.putDebug("${textChapter?.chapter?.title} 朗读结束跳转下一章并朗读")
        detachReadAloudFollowIfNeeded()
        val targetIndex = speechChapterIndex() + 1
        val hasNextChapter = targetIndex < effectiveChapterSize()
        // 只有阅读页正显示朗读书籍时，才做可见页同步；切到别的书后走独立取章
        val visibleSyncMoved = isSameBook && ReadBook.moveToNextChapter(true, syncReadAloudFollow = true)
        when (nextChapterDecision(
            hasNextSpeechChapter = hasNextChapter,
            visibleSyncMoved = visibleSyncMoved
        )) {
            SpeechFollowState.NextChapterDecision.ContinueWithVisibleSync -> {
                resumeReadAloudInternal()
                ensureSpeechChapterSwitch(targetIndex)
            }

            SpeechFollowState.NextChapterDecision.ContinueSpeechOnly -> {
                // 正文校验通过后才恢复播放态，避免空章/失败时通知栏和朗读条闪一下 PLAY
                loadSpeechChapterOnly(targetIndex, onReady = { markResumedInternal() })
            }

            SpeechFollowState.NextChapterDecision.Stop -> stopSelf()
        }
    }

    /**
     * 可见页同步只移动阅读窗口；章节未排版完成时不会发朗读启动请求。
     * 若宽限期内朗读游标仍未到目标章，服务自己取章，避免后台切章只改通知状态不出声。
     */
    private fun ensureSpeechChapterSwitch(targetIndex: Int) {
        val generation = readAloudGeneration.get()
        lifecycleScope.launch {
            delay(CHAPTER_SWITCH_FALLBACK_DELAY_MS)
            if (!isRun || generation != readAloudGeneration.get()) return@launch
            if (readAloudChapterIndex == targetIndex) return@launch
            AppLog.putDebug("可见页切章未启动朗读会话，独立取章兜底 index=$targetIndex")
            loadSpeechChapterOnly(targetIndex, onReady = { if (!pause) markResumedInternal() })
        }
    }

    private fun speechChapterIndex(): Int {
        return textChapter?.chapter?.index ?: 0
    }

    private fun detachReadAloudFollowIfNeeded() {
        if (!isSpeechBookVisible() && shouldSyncSpeechNavigation()) {
            detachReadAloudFollow()
        }
    }

    private fun saveSpeechProgress() {
        val bookUrl = speechBook?.bookUrl ?: return
        val chapter = textChapter ?: return
        // 落盘即重置节流计时: 暂停/销毁时的主动保存也让随后的进度回调不必重复写
        lastProgressSaveAt = SystemClock.elapsedRealtime()
        // 有真实回调的引擎只用真实位置落盘（估算推进偏快，不能写进进度）；纯估算引擎退回共享游标
        val position = if (hasRealTtsProgress) realTtsProgress else readAloudChapterStart
        ReadBook.uploadProgress(
            bookUrl = bookUrl,
            chapterIndex = chapter.chapter.index,
            chapterPos = position.coerceAtLeast(0),
            chapterTitle = chapter.title,
        )
    }

    /** 朗读章节数取启动时的快照，避免切书后被新书章节数污染 */
    private fun effectiveChapterSize(): Int {
        return speechChapterSize.takeIf { it > 0 } ?: ReadBook.simulatedChapterSize
    }

    private fun loadSpeechChapterOnly(
        chapterIndex: Int,
        startAtEnd: Boolean = false,
        onReady: (() -> Unit)? = null,
    ) {
        if (chapterIndex !in 0..<effectiveChapterSize()) return
        val book = speechBook ?: return
        val generation = readAloudGeneration.incrementAndGet()
        val source = speechBookSource
        val chapterSize = effectiveChapterSize()
        readAloudJob?.cancel()
        readAloudJob = execute(executeContext = IO) {
            if (generation != readAloudGeneration.get()) return@execute false
            val chapter = appDb.bookChapterDao.getChapter(book.bookUrl, chapterIndex)
                ?: return@execute false
            val content = BookHelp.getContent(book, chapter)
                ?: source?.let { CacheBook.getOrCreate(it, book).downloadAwait(chapter) }
                ?: "加载正文失败\n${if (book.isLocal) "无内容" else "没有书源"}"
            val contentProcessor = ContentProcessor.get(book)
            val displayTitle = chapter.getDisplayTitle(
                contentProcessor.getTitleReplaceRules(),
                book.getUseReplaceRule()
            )
            val contents = contentProcessor.getContent(book, chapter, content, includeTitle = false)
            val nextTextChapter = ChapterProvider.getTextChapterAsync(
                this,
                book,
                chapter,
                displayTitle,
                contents,
                chapterSize
            )
            // 排版通道关闭后才能取得完整段落和页码
            for (page in nextTextChapter.layoutChannel) {
                if (page.index > 0) continue
            }
            val nextContentList = nextTextChapter.getNeedReadAloud(0, readAloudByPage, 0)
                .split("\n")
                .filter { it.isNotEmpty() }
            if (nextContentList.isEmpty()) {
                withContext(Main.immediate) {
                    if (generation == readAloudGeneration.get()) stopSelf()
                }
                return@execute false
            }
            val startPosition = if (startAtEnd) nextTextChapter.getLastParagraphPosition() else 0
            val startParagraph = nextTextChapter.getParagraphNum(
                startPosition + 1,
                readAloudByPage,
            ) - 1
            val paragraphs = nextTextChapter.getParagraphs(readAloudByPage)
            val paragraphPosition = startPosition - paragraphs[startParagraph].chapterPosition
            val startPageIndex = nextTextChapter.getPageIndexByCharIndex(startPosition)
            ensureActive()
            withContext(Main.immediate) {
                if (generation != readAloudGeneration.get()) return@withContext false
                textChapter = nextTextChapter
                updateReadAloudChapterIndex(chapter.index)
                readAloudChapterStart = startPosition
                realTtsProgress = startPosition
                hasRealTtsProgress = false
                pageIndex = startPageIndex
                readAloudNumber = startPosition
                nowSpeak = startParagraph
                paragraphStartPos = paragraphPosition
                contentList = nextContentList
                if (startAtEnd) toLast = false
                updateSpeechMetadata(book.name, nextTextChapter.title)
                // 正文已校验非空：由调用方决定是否在这里恢复播放态（切章场景延后广播 PLAY）
                onReady?.invoke()
                saveSpeechProgress()
                upTtsProgress(startPosition, trackReal = false)
                if (!pause) {
                    play()
                } else {
                    pageChanged = true
                    upReadAloudNotification()
                    postEvent(EventBus.ALOUD_STATE, Status.PAUSE)
                }
                true
            }
        }.onError(Main) {
            if (it !is CancellationException && generation == readAloudGeneration.get()) {
                AppLog.put("加载朗读下一章出错\n${it.localizedMessage}", it, true)
                stopSelf()
            }
        }
    }

    private fun initPhoneStateListener() {
        val needRegister = AppConfig.ignoreAudioFocus && AppConfig.pauseReadAloudWhilePhoneCalls
        if (needRegister && registeredPhoneStateListener) {
            return
        }
        if (needRegister) {
            registerPhoneStateListener(phoneStateListener)
        } else {
            unregisterPhoneStateListener(phoneStateListener)
        }
    }

    private fun unregisterPhoneStateListener(l: PhoneStateListener) {
        if (registeredPhoneStateListener) {
            withReadPhoneStatePermission {
                telephonyManager.listen(l, PhoneStateListener.LISTEN_NONE)
                registeredPhoneStateListener = false
            }
        }
    }

    private fun registerPhoneStateListener(l: PhoneStateListener) {
        withReadPhoneStatePermission {
            telephonyManager.listen(l, PhoneStateListener.LISTEN_CALL_STATE)
            registeredPhoneStateListener = true
        }
    }

    private fun withReadPhoneStatePermission(block: () -> Unit) {
        try {
            block.invoke()
        } catch (_: SecurityException) {
            PermissionsCompat.Builder()
                .addPermissions(Permissions.READ_PHONE_STATE)
                .rationale(R.string.read_aloud_read_phone_state_permission_rationale)
                .onGranted {
                    try {
                        block.invoke()
                    } catch (_: SecurityException) {
                        LogUtils.d(TAG, "Grant read phone state permission fail.")
                    }
                }
                .request()
        }
    }

    @Suppress("OVERRIDE_DEPRECATION")
    inner class ReadAloudPhoneStateListener : PhoneStateListener() {
        override fun onCallStateChanged(state: Int, phoneNumber: String?) {
            super.onCallStateChanged(state, phoneNumber)
            when (state) {
                TelephonyManager.CALL_STATE_IDLE -> {
                    if (needResumeOnCallStateIdle) {
                        AppLog.put("来电结束,继续朗读")
                        resumeReadAloud()
                    } else {
                        AppLog.put("来电结束")
                    }
                }

                TelephonyManager.CALL_STATE_RINGING -> {
                    if (!pause) {
                        AppLog.put("来电响铃,暂停朗读")
                        needResumeOnCallStateIdle = true
                        pauseReadAloud()
                    } else {
                        AppLog.put("来电响铃")
                    }
                }

                TelephonyManager.CALL_STATE_OFFHOOK -> {
                    AppLog.put("来电接听,不做处理")
                }
            }
        }
    }

}
