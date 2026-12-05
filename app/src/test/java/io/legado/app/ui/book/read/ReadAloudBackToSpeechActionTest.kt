package io.legado.app.ui.book.read

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ReadAloudBackToSpeechActionTest {

    @Test
    fun `bottom row owns back to speaking position control`() {
        val host = readProjectFile("src/main/res/layout/activity_book_read.xml")
        val dialog = readProjectFile("src/main/res/layout/dialog_read_aloud.xml")

        assertTrue(host.contains("@+id/ll_detached_back"))
        assertTrue(host.contains("@string/read_aloud_back_short"))
        assertFalse(dialog.contains("@+id/iv_back_to_speech"))
    }

    @Test
    fun `read aloud dialog does not bind a duplicate back action`() {
        val dialogKt = readProjectFile("src/main/java/io/legado/app/ui/book/read/config/ReadAloudDialog.kt")

        assertFalse(dialogKt.contains("ivBackToSpeech"))
        assertFalse(dialogKt.contains("callBack?.backToSpeakingPosition()"))
    }

    @Test
    fun `floating back action restores follow and requests jump`() {
        val activityKt = readProjectFile("src/main/java/io/legado/app/ui/book/read/ReadBookActivity.kt")

        assertTrue(activityKt.contains("llDetachedBack.setOnClickListener"))
        assertTrue(activityKt.contains("override fun backToSpeakingPosition()"))
        assertTrue(activityKt.contains("ReadAloud.restoreReadAloudFollow()"))
    }

    @Test
    fun `cross chapter jump opens the speaking chapter at the spoken position`() {
        val activityKt = readProjectFile("src/main/java/io/legado/app/ui/book/read/ReadBookActivity.kt")

        // Cross-chapter must be precise: open the speaking chapter AT the spoken char position,
        // not just the chapter start.
        assertTrue(activityKt.contains("ReadBook.openChapter(speakingChapterIndex,"))
    }

    @Test
    fun `back to speaking position strings are localized`() {
        val defaultStrings = readProjectFile("src/main/res/values/strings.xml")
        val zhStrings = readProjectFile("src/main/res/values-zh/strings.xml")

        assertTrue(defaultStrings.contains("<string name=\"back_to_speaking_position\">Back to speaking position</string>"))
        assertTrue(zhStrings.contains("<string name=\"back_to_speaking_position\">回到朗读位置</string>"))
    }

    private fun readProjectFile(pathInApp: String): String {
        val candidates = listOf(
            File(pathInApp),
            File("app/$pathInApp")
        )
        return candidates.first { it.isFile }.readText()
    }
}
