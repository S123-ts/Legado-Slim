package io.legado.app.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ReadAloudFollowPositionRegressionTest {

    @Test
    fun contentLoadFinishPreservesAttachedSpeechNavigationWhenSpeechServiceIsRunning() {
        val readBookKt = readProjectFile("src/main/java/io/legado/app/model/ReadBook.kt")

        assertTrue(
            readBookKt.contains("syncReadAloudFollow = BaseReadAloudService.shouldSyncSpeechNavigation()")
        )
        assertTrue(readBookKt.contains("private fun curPageChanged("))
        assertTrue(readBookKt.contains("pageChanged: Boolean = false,"))
        assertTrue(readBookKt.contains("syncReadAloudFollow: Boolean = false"))
    }

    @Test
    fun speechSyncGatingPreservesManualNavigationDetachAndDetachedVisiblePageBehavior() {
        val readBookKt = readProjectFile("src/main/java/io/legado/app/model/ReadBook.kt")
        val serviceKt = readProjectFile("src/main/java/io/legado/app/service/BaseReadAloudService.kt")

        assertTrue(readBookKt.contains("if (updateReadAloud && BaseReadAloudService.isRun && it.isCompleted)"))
        assertTrue(readBookKt.contains("if (!syncReadAloudFollow)"))
        assertTrue(readBookKt.contains("curPageChanged(syncReadAloudFollow = syncReadAloudFollow)"))
        assertTrue(serviceKt.contains("fun shouldSyncSpeechNavigation(): Boolean"))
        assertTrue(serviceKt.contains("return speechFollowState.shouldSyncSpeechNavigation()"))
    }

    @Test
    fun mediaChapterSkipUsesReadAloudServiceCommandsWhileTtsIsRunning() {
        val receiverKt = readProjectFile("src/main/java/io/legado/app/receiver/MediaButtonReceiver.kt")
        val readAloudKt = readProjectFile("src/main/java/io/legado/app/model/ReadAloud.kt")

        assertTrue(receiverKt.contains("ReadAloud.prevChapter(context)"))
        assertTrue(receiverKt.contains("ReadAloud.nextChapter(context)"))
        assertTrue(readAloudKt.contains("fun prevChapter(context: Context)"))
        assertTrue(readAloudKt.contains("intent.action = IntentAction.prev"))
        assertTrue(readAloudKt.contains("fun nextChapter(context: Context)"))
        assertTrue(readAloudKt.contains("intent.action = IntentAction.next"))
    }

    @Test
    fun detachedPreviousChapterMovesOnlyTheSpeechCursor() {
        val serviceKt = readProjectFile("src/main/java/io/legado/app/service/BaseReadAloudService.kt")
        val prevChapterBody = serviceKt.substringAfter("open fun prevChapter()")
            .substringBefore("open fun nextChapter(")

        // 可见页同步必须同时满足「跟随朗读」与「朗读书正显示在阅读页」，缺一不可
        assertTrue(
            prevChapterBody.contains("if (shouldSyncSpeechNavigation() && isSpeechBookVisible())")
        )
        // 不允许留下只判跟随、漏判可见性的分支，否则切到别的书也会被翻页
        assertFalse(prevChapterBody.contains("if (shouldSyncSpeechNavigation())"))
        assertTrue(prevChapterBody.contains("loadSpeechChapterOnly(speechChapterIndex() - 1)"))
        // 可见性不满足时落到 else 分支：只挪朗读游标，不动可见页
        assertTrue(
            prevChapterBody.contains(
                "ReadBook.moveToPrevChapter(true, toLast = false, syncReadAloudFollow = true)"
            )
        )
        assertTrue(serviceKt.contains("loadSpeechChapterOnly(speechChapterIndex() + 1,"))
    }

    @Test
    fun rapidPageRestartsCancelStaleReadAloudPreparation() {
        val serviceKt = readProjectFile("src/main/java/io/legado/app/service/BaseReadAloudService.kt")
        val preparation = serviceKt.substringAfter("private fun newReadAloud(")
            .substringBefore("    @SuppressLint")

        assertTrue(preparation.contains("readAloudJob?.cancel()"))
        assertTrue(preparation.contains("readAloudJob = execute(executeContext = IO)"))
        assertTrue(serviceKt.contains("private val readAloudGeneration = AtomicLong()"))
        assertTrue(preparation.contains("val prepared = PreparedReadAloud("))
        assertTrue(preparation.contains("withContext(Main.immediate)"))
        val generationGate = preparation.indexOf(
            "if (generation != readAloudGeneration.get()) return@withContext"
        )
        val firstCommit = preparation.indexOf("this@BaseReadAloudService.pageIndex")
        assertTrue(generationGate >= 0 && generationGate < firstCommit)
        assertTrue(
            preparation.indexOf("readAloudJob?.cancel()") < preparation.indexOf("playStop()")
        )
    }

    @Test
    fun manualPageTurnStopsAutomaticPageFollowingUntilSpeechCatchesUp() {
        val ttsKt = readProjectFile("src/main/java/io/legado/app/service/TTSReadAloudService.kt")
        val serviceKt = readProjectFile("src/main/java/io/legado/app/service/BaseReadAloudService.kt")
        val httpKt = readProjectFile("src/main/java/io/legado/app/service/HttpReadAloudService.kt")
        val readBookKt = readProjectFile("src/main/java/io/legado/app/model/ReadBook.kt")

        // 三条自动翻页路径都必须先判跟随状态，手动翻页后只推进朗读页游标
        val moveToSpeechPage = ttsKt.substringAfter("private fun moveToSpeechPage(position: Int)")
            .substringBefore("private fun startEstimatedPageProgress")
        assertTrue(moveToSpeechPage.contains("if (!shouldSyncSpeechNavigation())"))
        assertTrue(moveToSpeechPage.contains("pageIndex = targetPageIndex"))

        val nextP = serviceKt.substringAfter("private fun nextP()")
            .substringBefore("private fun setTimer(")
        assertTrue(nextP.contains("isSpeechBookVisible() && shouldSyncSpeechNavigation()"))

        val upPlayPos = httpKt.substringAfter("private fun upPlayPos()")
            .substringBefore("override fun upSpeechRate")
        assertTrue(upPlayPos.contains("if (BaseReadAloudService.shouldSyncSpeechNavigation())"))

        // 朗读进度落盘不得把用户手动翻到的位置改回朗读位置，否则永远无法恢复跟随
        val uploadProgress = readBookKt.substringAfter("speechProgressScope.launch")
            .substringBefore("private fun resetReadRecord")
        assertTrue(uploadProgress.contains("if (ReadAloud.followReadAloudPosition)"))
        assertTrue(uploadProgress.contains("this@ReadBook.durChapterPos = chapterPos"))
    }

    private fun readProjectFile(pathInApp: String): String {
        val candidates = listOf(
            File(pathInApp),
            File("app/$pathInApp")
        )
        return candidates.first { it.isFile }.readText()
    }
}
