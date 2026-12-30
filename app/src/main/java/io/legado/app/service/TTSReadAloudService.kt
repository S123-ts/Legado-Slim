package io.legado.app.service

import android.app.PendingIntent
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import io.legado.app.R
import io.legado.app.constant.AppConst
import io.legado.app.constant.AppLog
import io.legado.app.constant.AppPattern
import io.legado.app.exception.NoStackTraceException
import io.legado.app.help.MediaHelp
import io.legado.app.help.config.AppConfig
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.lib.dialogs.SelectItem
import io.legado.app.model.ReadAloud
import io.legado.app.model.ReadBook
import io.legado.app.ui.book.read.page.entities.TextChapter
import io.legado.app.utils.GSON
import io.legado.app.utils.LogUtils
import io.legado.app.utils.buildMainHandler
import io.legado.app.utils.fromJsonObject
import io.legado.app.utils.servicePendingIntent
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.Dispatchers.Main
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

internal fun pendingSpeechPageMoves(currentPageIndex: Int, targetPageIndex: Int): Int =
    (targetPageIndex - currentPageIndex).coerceAtLeast(0)

/** 保持段落完整，除非引擎的 UTF-16 输入上限必须拆分。 */
internal fun speechChunkEnd(text: String, start: Int, limit: Int): Int {
    var end = minOf(text.length, start + limit)
    if (end == text.length) return end
    val boundary = text.lastIndexOfAny(charArrayOf('。', '！', '？', '.', '!', '?', '；', ';', ' '), end - 1)
    if (boundary >= start) return boundary + 1
    if (Character.isHighSurrogate(text[end - 1]) && Character.isLowSurrogate(text[end])) end--
    return end
}

/**
 * 估算朗读 chunk 内需要推进视觉的章内字符位置：段首 + 页首。
 *
 * 段首决定段落级高亮换段，页首决定页面跟随；两者缺一都会表现为
 * 「语音读过去了、高亮/页面还停在原处」。供无逐字回调的引擎使用。
 */
internal fun estimatedAloudBoundaries(
    chapter: TextChapter,
    fromPageIndex: Int,
    chunkStart: Int,
    chunkEnd: Int
): List<Int> {
    if (fromPageIndex < 0 || chunkEnd <= chunkStart) return emptyList()
    val boundaries = sortedSetOf<Int>()
    // 段首：段落级高亮只在跨段时换段
    chapter.getParagraphs(false).forEach { paragraph ->
        val position = paragraph.chapterPosition
        if (position > chunkStart && position < chunkEnd) boundaries.add(position)
    }
    // 页首：页面跟随
    for (index in (fromPageIndex + 1) until chapter.pageSize) {
        val position = chapter.getReadLength(index)
        if (position >= chunkEnd) break
        if (position > chunkStart) boundaries.add(position)
    }
    return boundaries.toList()
}

/** 按标定的每字毫秒数估算读到页边界还需多久。 */
internal fun estimatedBoundaryDelayMs(msPerChar: Float, fromPosition: Int, boundary: Int): Long {
    if (msPerChar <= 0f || boundary <= fromPosition) return 0L
    return ((boundary - fromPosition) * msPerChar).toLong().coerceAtLeast(0L)
}

/**
 * 本地朗读
 */
class TTSReadAloudService : BaseReadAloudService() {

    private var textToSpeech: TextToSpeech? = null
    private var ttsInitFinish = false
    private var ttsInitGeneration = 0L
    /** TTS 初始化完成前收到的播放请求；初始化期间用户暂停会清掉它 */
    private var playRequestedBeforeInit = false
    private val ttsUtteranceListener = TTSUtteranceListener()
    private var speakJob: Coroutine<*>? = null
    private val playbackSessionId = AtomicLong()
    private val callbackHandler by lazy { buildMainHandler() }
    private val TAG = "TTSReadAloudService"

    // 无 onRangeStart 的引擎（如 MultiTTS）用真实朗读时长标定视觉页推进
    private val utteranceEnds = ConcurrentHashMap<String, Int>()
    private var estimatedPageJob: Coroutine<*>? = null
    private var rangeProgressAvailable = false
    private var utteranceStartedAt = 0L
    private var utteranceStartPosition = 0
    private var estimatedProgressPosition = 0
    private var msPerChar = 250f

    /** 媒体控件进度优先用实测单字耗时，避免与真实语音速度偏差过大。 */
    override val mediaMsPerChar: Float
        get() = msPerChar

    override fun onCreate() {
        super.onCreate()
        kotlin.runCatching {
            initTts()
        }.onFailure {
            AppLog.put("${getString(R.string.tts_init_failed)}\n$it", it, true)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        clearTTS()
    }

    @Synchronized
    private fun initTts() {
        ttsInitFinish = false
        val generation = ++ttsInitGeneration
        val listener = TextToSpeech.OnInitListener { status ->
            // 构造与关闭可能先于异步初始化回调完成。
            callbackHandler.post { onTtsInitialized(generation, status) }
        }
        val engine = GSON.fromJsonObject<SelectItem<String>>(ReadAloud.ttsEngine).getOrNull()?.value
        LogUtils.d(TAG, "initTts engine:$engine")
        textToSpeech = if (engine.isNullOrBlank()) {
            TextToSpeech(this, listener)
        } else {
            TextToSpeech(this, listener, engine)
        }
        upSpeechRate()
    }

    @Synchronized
    fun clearTTS() {
        ttsInitGeneration++
        playbackSessionId.incrementAndGet()
        cancelEstimatedPageProgress()
        utteranceEnds.clear()
        rangeProgressAvailable = false
        textToSpeech?.runCatching {
            stop()
            shutdown()
        }
        textToSpeech = null
        ttsInitFinish = false
    }

    @Synchronized
    private fun onTtsInitialized(generation: Long, status: Int) {
        if (generation != ttsInitGeneration) return
        if (status == TextToSpeech.SUCCESS) {
            textToSpeech?.let {
                it.setOnUtteranceProgressListener(ttsUtteranceListener)
                ttsInitFinish = true
                // 初始化完成前已请求播放、或当前仍在播放态才续播；期间用户点过暂停则保持暂停
                if (playRequestedBeforeInit || !pause) {
                    playRequestedBeforeInit = false
                    play()
                }
            }
        } else {
            toastOnUi(R.string.tts_init_failed)
        }
    }

    @Synchronized
    override fun play() {
        val sessionId = playbackSessionId.incrementAndGet()
        cancelEstimatedPageProgress()
        utteranceEnds.clear()
        if (!ttsInitFinish) {
            // 初始化完成后由 onTtsInitialized 续播；不在此丢弃启动请求
            playRequestedBeforeInit = true
            return
        }
        playRequestedBeforeInit = false
        if (!requestFocus()) return
        if (contentList.isEmpty()) {
            AppLog.putDebug("朗读列表为空")
            ReadBook.readAloud()
            return
        }
        super.play()
        MediaHelp.playSilentSound(this@TTSReadAloudService)
        speakJob?.cancel()
        val startSpeak = nowSpeak
        val startParagraphPos = paragraphStartPos
        val speechChapter = textChapter ?: return
        val paragraphs = speechChapter.getParagraphs(readAloudByPage)
        val queuedContent = contentList
        speakJob = execute {
            LogUtils.d(TAG, "朗读列表大小 ${contentList.size}")
            LogUtils.d(TAG, "朗读页数 ${textChapter?.pageSize}")
            if (textToSpeech == null) throw NoStackTraceException("tts is null")
            val contentList = queuedContent
            val punctuation = SystemSpeechPunctuation.fromPreference(
                AppConfig.systemSpeechPunctuation
            )
            var isAddedText = false
            for (i in startSpeak until contentList.size) {
                ensureActive()
                if (!isCurrentPlayback(sessionId)) return@execute
                val paragraphText = contentList[i]
                val paragraph = paragraphs[i]
                val firstOffset = if (i == startSpeak) startParagraphPos else 0
                val text = paragraphText.substring(firstOffset)
                if (text.matches(AppPattern.notReadAloudRegex)) continue
                var chunkStart = paragraph.chapterPosition + firstOffset
                val textEnd = chunkStart + text.length
                // 视觉分页不是朗读边界，在这里切会改变字音；按真实 range 回调走，
                // 无 range 的引擎只报段/块起点。显式按页朗读已在 contentList 中处理。
                while (chunkStart < textEnd) {
                    val chunkEnd = paragraph.chapterPosition + systemSpeechChunkEnd(
                        paragraphText,
                        chunkStart - paragraph.chapterPosition,
                        TextToSpeech.getMaxSpeechInputLength(),
                        punctuation
                    )
                    val chunk = paragraphText.substring(
                        chunkStart - paragraph.chapterPosition, chunkEnd - paragraph.chapterPosition
                    )
                    val result = speakCurrent(
                        sessionId, chunk,
                        if (isAddedText) TextToSpeech.QUEUE_ADD else TextToSpeech.QUEUE_FLUSH,
                        i, chunkStart, chunkEnd == textEnd
                    ) ?: return@execute
                    if (result == TextToSpeech.ERROR) {
                        if (!isAddedText) {
                            AppLog.put("tts出错 尝试重新初始化")
                            clearTTS()
                            initTts()
                            return@execute
                        }
                        AppLog.put("tts朗读出错:$chunk")
                    }
                    isAddedText = true
                    chunkStart = chunkEnd
                }
            }
            LogUtils.d(TAG, "朗读内容添加完成")
            if (!isAddedText && isCurrentPlayback(sessionId)) {
                playStop()
                val stoppedSessionId = playbackSessionId.get()
                delay(1000)
                if (stoppedSessionId == playbackSessionId.get()) nextChapter(auto = true)
            }
        }.onError {
            AppLog.put("tts朗读出错\n${it.localizedMessage}", it, true)
        }
    }

    @Synchronized
    override fun playStop() {
        playbackSessionId.incrementAndGet()
        speakJob?.cancel()
        cancelEstimatedPageProgress()
        textToSpeech?.runCatching {
            stop()
        }
    }

    override fun upSpeechRate(reset: Boolean) {
        if (AppConfig.ttsFlowSys) {
            if (reset) {
                clearTTS()
                initTts()
            }
        } else {
            val speechRate = (AppConfig.ttsSpeechRate + 5) / 10f
            textToSpeech?.setSpeechRate(speechRate)
        }
    }

    override fun pauseReadAloud(abandonFocus: Boolean) {
        super.pauseReadAloud(abandonFocus)
        playRequestedBeforeInit = false
        playStop()
    }

    override fun resumeReadAloud() {
        super.resumeReadAloud()
        // 焦点申请失败时 super 已回到暂停态，不再继续 play()
        if (pause) return
        play()
    }

    /**
     * 朗读监听
     */
    private inner class TTSUtteranceListener : UtteranceProgressListener() {

        private val TAG = "TTSUtteranceListener"
        private var startCallbackLogged = false
        private var rangeCallbackLogged = false

        override fun onStart(s: String) {
            dispatchCurrentCallback(s) {
                val msg = "onStart nowSpeak:$nowSpeak pageIndex:$pageIndex utteranceId:$s"
                LogUtils.d(TAG, msg)
                if (AppConfig.recordLog && !startCallbackLogged) {
                    startCallbackLogged = true
                    AppLog.putDebug("$TAG $msg")
                }
                if (textChapter != null) {
                    if (contentList[nowSpeak].matches(AppPattern.notReadAloudRegex)) {
                        nextParagraph()
                    }
                    val position = utterancePosition(s)
                    moveToSpeechPage(position)
                    upTtsProgress(position)
                    startEstimatedPageProgress(s, position)
                }
            }
        }

        override fun onDone(s: String) {
            dispatchCurrentCallback(s) {
                LogUtils.d(TAG, "onDone utteranceId:$s")
                finishEstimatedPageProgress(s)
                if (s.substringAfterLast(':') != "false") nextParagraph()
            }
        }

        override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
            super.onRangeStart(utteranceId, start, end, frame)
            dispatchCurrentCallback(utteranceId) {
                if (!rangeProgressAvailable) {
                    rangeProgressAvailable = true
                    estimatedPageJob?.cancel()
                }
                val msg =
                    "onRangeStart nowSpeak:$nowSpeak pageIndex:$pageIndex utteranceId:$utteranceId start:$start end:$end frame:$frame"
                LogUtils.d(TAG, msg)
                if (AppConfig.recordLog && !rangeCallbackLogged) {
                    rangeCallbackLogged = true
                    AppLog.putDebug("$TAG $msg")
                }
                val position = utterancePosition(utteranceId) + start
                moveToSpeechPage(position)
                upTtsProgress(position)
            }
        }

        override fun onError(utteranceId: String?, errorCode: Int) {
            dispatchCurrentCallback(utteranceId) {
                LogUtils.d(
                    TAG,
                    "onError nowSpeak:$nowSpeak pageIndex:$pageIndex utteranceId:$utteranceId errorCode:$errorCode"
                )
                if (utteranceId != null) {
                    utteranceEnds.remove(utteranceId)
                    cancelEstimatedPageProgress()
                }
                if (utteranceId?.substringAfterLast(':') != "false") nextParagraph()
            }
        }

        private fun nextParagraph() {
            //跳过全标点段落
            do {
                paragraphStartPos = 0
                nowSpeak++
                if (nowSpeak >= contentList.size) {
                    nextChapter(auto = true)
                    return
                }
                readAloudNumber = checkNotNull(textChapter).getParagraphs(readAloudByPage)[nowSpeak].chapterPosition
            } while (contentList[nowSpeak].matches(AppPattern.notReadAloudRegex))
            // 段切换即把高亮推到新段起点：无逐字回调的引擎下一段 onStart 会明显滞后
            upTtsProgress(readAloudNumber)
        }

        @Deprecated("Deprecated in Java")
        override fun onError(s: String) {
            dispatchCurrentCallback(s) {
                LogUtils.d(TAG, "onError nowSpeak:$nowSpeak pageIndex:$pageIndex s:$s")
                utteranceEnds.remove(s)
                cancelEstimatedPageProgress()
                if (s.substringAfterLast(':') != "false") nextParagraph()
            }
        }

    }

    private fun moveToSpeechPage(position: Int): Boolean {
        if (!isSpeechBookVisible()) return false
        val targetPageIndex = textChapter?.getPageIndexByCharIndex(position) ?: return false
        val moves = pendingSpeechPageMoves(pageIndex, targetPageIndex)
        // 手动翻页后不再自动翻页：只推进朗读页游标，等读到用户停留的那页再恢复跟随
        if (!shouldSyncSpeechNavigation()) {
            pageIndex = targetPageIndex
            return false
        }
        repeat(moves) {
            pageIndex++
            ReadBook.moveToNextPage(syncReadAloudFollow = true)
        }
        return moves > 0
    }

    private fun startEstimatedPageProgress(utteranceId: String, position: Int) {
        if (rangeProgressAvailable) return
        val chapter = textChapter ?: return
        val chunkEnd = utteranceEnds[utteranceId] ?: return
        val boundaries = estimatedAloudBoundaries(chapter, pageIndex, position, chunkEnd)
        val sessionId = playbackSessionId.get()
        utteranceStartedAt = SystemClock.elapsedRealtime()
        utteranceStartPosition = position
        estimatedProgressPosition = position
        estimatedPageJob?.cancel()
        if (boundaries.isEmpty()) return
        // 朗读回调运行在主线程，估算推进同样在主线程，避免与页面状态竞争。
        // 估算位置只做视觉推进（高亮 + 翻页），标记 estimated 以免污染阅读进度落盘；
        // 真实 onStart/onRangeStart 到达后仍以真实位置为准。
        estimatedPageJob = execute(context = Main) {
            for (boundary in boundaries) {
                delay(estimatedBoundaryDelayMs(msPerChar, estimatedProgressPosition, boundary))
                ensureActive()
                if (!isCurrentPlayback(sessionId) || rangeProgressAvailable) return@execute
                // 手动翻页只脱离页面跟随，高亮仍要跟着语音走，不能整段停摆
                if (shouldSyncSpeechNavigation()) moveToSpeechPage(boundary)
                if (boundary > readAloudChapterStart) {
                    upTtsProgress(boundary, estimated = true)
                }
                estimatedProgressPosition = boundary
            }
        }
    }

    private fun finishEstimatedPageProgress(utteranceId: String) {
        val chunkEnd = utteranceEnds.remove(utteranceId)
        if (chunkEnd != null && utteranceStartedAt > 0L && !rangeProgressAvailable) {
            val elapsed = SystemClock.elapsedRealtime() - utteranceStartedAt
            val chars = chunkEnd - utteranceStartPosition
            if (chars > 0 && elapsed > 0L) {
                msPerChar = (elapsed.toFloat() / chars).coerceIn(80f, 600f)
            }
            // 估算偏慢时补翻，避免退化成「读完才翻」；已翻到段末所在页则不动。
            // 同样只翻页：朗读位置交给 onStart/onDone 的真实段起点。
            val chapter = textChapter
            if (chapter != null && estimatedProgressPosition < chunkEnd) {
                val reachedPage = chapter.getPageIndexByCharIndex(estimatedProgressPosition)
                val endPage = chapter.getPageIndexByCharIndex(chunkEnd)
                if (endPage > reachedPage && shouldSyncSpeechNavigation()) {
                    moveToSpeechPage(chunkEnd)
                }
            }
        }
        cancelEstimatedPageProgress()
    }

    private fun cancelEstimatedPageProgress() {
        estimatedPageJob?.cancel()
        estimatedPageJob = null
        utteranceStartedAt = 0L
    }

    private fun utterancePosition(id: String?): Int =
        id?.split(':', limit = 5)?.getOrNull(3)?.toIntOrNull() ?: readAloudNumber

    private fun utteranceId(sessionId: Long, index: Int, position: Int, last: Boolean): String {
        return "${AppConst.APP_TAG}:$sessionId:$index:$position:$last"
    }

    private fun speakCurrent(
        sessionId: Long,
        text: String,
        queueMode: Int,
        index: Int,
        position: Int,
        last: Boolean
    ): Int? {
        synchronized(this) {
            if (!isCurrentPlayback(sessionId)) return null
            val tts = textToSpeech ?: return TextToSpeech.ERROR
            val id = utteranceId(sessionId, index, position, last)
            utteranceEnds[id] = position + text.length
            return tts.runCatching {
                speak(text, queueMode, null, id)
            }.getOrElse {
                utteranceEnds.remove(id)
                AppLog.put("tts出错\n${it.localizedMessage}", it, true)
                TextToSpeech.ERROR
            }
        }
    }

    private fun isCurrentPlayback(sessionId: Long): Boolean {
        return sessionId == playbackSessionId.get()
    }

    private fun dispatchCurrentCallback(utteranceId: String?, block: () -> Unit) {
        val prefix = "${AppConst.APP_TAG}:"
        val sessionId = utteranceId
            ?.takeIf { it.startsWith(prefix) }
            ?.substringAfter(prefix)
            ?.substringBefore(':')
            ?.toLongOrNull()
            ?: return
        if (sessionId != playbackSessionId.get()) return
        callbackHandler.post {
            synchronized(this) {
                if (sessionId == playbackSessionId.get()) block()
            }
        }
    }

    override fun aloudServicePendingIntent(actionStr: String): PendingIntent? {
        return servicePendingIntent<TTSReadAloudService>(actionStr)
    }

}
