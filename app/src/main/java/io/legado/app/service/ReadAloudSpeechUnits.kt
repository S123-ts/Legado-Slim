package io.legado.app.service

import io.legado.app.constant.AppPattern

/** 系统 TTS 朗读分片粒度；仅影响系统 TTS 队列，在线朗读不受影响。 */
internal enum class SystemSpeechPunctuation(val value: String) {
    AUTO("auto"),
    SENTENCE("sentence"),
    COMMA("comma"),
    PARAGRAPH("paragraph");

    companion object {
        fun fromPreference(value: String?): SystemSpeechPunctuation =
            entries.firstOrNull { it.value == value } ?: AUTO
    }
}

private const val sentenceMarks = "。！？．.!?…"
private const val clauseMarks = sentenceMarks + "，,"
private const val closingMarks = "\"')]｝」』）”’"

private val englishTitles = setOf("mr", "mrs", "ms", "dr", "prof", "sr", "jr", "st")

private fun Char.isAsciiLetter(): Boolean = this in 'A'..'Z' || this in 'a'..'z'

private fun String.isNumberSeparator(index: Int, mark: Char): Boolean {
    val prev = getOrNull(index - 1) ?: return false
    val next = getOrNull(index + 1) ?: return false
    if (prev.isDigit() && next.isDigit()) return true
    return mark in ".．" && next.isDigit() && (prev.isWhitespace() || prev in "+-−")
}

private fun String.isEnglishAbbreviation(period: Int): Boolean {
    if (getOrNull(period - 1)?.isAsciiLetter() != true) return false
    val next = getOrNull(period + 1) ?: return false
    if (next.isAsciiLetter()) return true
    if (getOrNull(period - 2) == '.' && getOrNull(period - 3)?.isAsciiLetter() == true) return true
    var cursor = period + 1
    while (cursor < length && this[cursor].isWhitespace()) cursor++
    val nextInitial = getOrNull(cursor) ?: return false
    if (!nextInitial.isAsciiLetter()) return false
    var start = period - 1
    while (start > 0 && this[start - 1].isAsciiLetter()) start--
    return (period - start == 1 && nextInitial.isUpperCase()) ||
        substring(start, period).lowercase() in englishTitles
}

private fun String.punctuationBoundary(start: Int, limit: Int, marks: String): Int? {
    val end = minOf(length, start + limit)
    val silent = AppPattern.notReadAloudRegex.toPattern().matcher(this)
    var i = start
    while (i < end) {
        val mark = this[i++]
        if (mark !in marks || isNumberSeparator(i - 1, mark) ||
            (mark == '.' && isEnglishAbbreviation(i - 1))
        ) continue
        var next = i
        while (next < end && (this[next] in marks || this[next] in closingMarks)) next++
        if (silent.region(start, next).matches()) continue
        if (next < end && end == length && silent.region(next, end).matches()) return end
        return next
    }
    return null
}

/** 返回系统 TTS 下一次入队时的分片终点（章内坐标）。 */
internal fun systemSpeechChunkEnd(
    text: String,
    start: Int,
    limit: Int,
    punctuation: SystemSpeechPunctuation = SystemSpeechPunctuation.AUTO
): Int {
    when (punctuation) {
        SystemSpeechPunctuation.AUTO -> return speechChunkEnd(text, start, limit)
        SystemSpeechPunctuation.PARAGRAPH -> {
            var end = minOf(text.length, start + limit)
            if (end < text.length && Character.isHighSurrogate(text[end - 1]) &&
                Character.isLowSurrogate(text[end])
            ) end--
            return end
        }

        SystemSpeechPunctuation.SENTENCE,
        SystemSpeechPunctuation.COMMA -> {
            val marks = if (punctuation == SystemSpeechPunctuation.COMMA) {
                clauseMarks
            } else {
                sentenceMarks
            }
            return text.punctuationBoundary(start, limit, marks)
                ?: speechChunkEnd(text, start, limit)
        }
    }
}
