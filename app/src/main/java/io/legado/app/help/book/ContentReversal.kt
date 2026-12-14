package io.legado.app.help.book

import io.legado.app.constant.AppPattern

// 保留阅读器标记原位：挪动段落末尾的书评图会把它挂到别的文字上。
// 尤其不要改写 src JSON。
private val readerMarkup = Regex(
    "${AppPattern.useHtmlRegex.pattern}|${AppPattern.imgPattern.pattern()}|" +
        "\\[newpage\\]|<!--[\\s\\S]*?-->|</?[a-zA-Z](?:[^<>\"']|\"[^\"]*\"|'[^']*')*>|" +
        "&(?:#\\d+|#x[\\da-fA-F]+|[a-zA-Z][a-zA-Z0-9]*);",
    RegexOption.DOT_MATCHES_ALL,
)
private val richContentBoundary = Regex("${readerMarkup.pattern}|\\r\\n|\\r|\\n", RegexOption.DOT_MATCHES_ALL)
private val mirroredSymbols = buildMap {
    "“”‘’【】()<>{}[]（）《》〈〉〖〗〔〕『』「」｛｝≤≥≦≧⊆⊇⊂⊃◢◣◤◥←→↖↗↙↘☜☞꧁꧂╭╮╰╯«»〝〞＜＞［］｢｣"
        .chunked(2).forEach { pair ->
            put(pair[0].code, pair[1].code)
            put(pair[1].code, pair[0].code)
        }
}

internal fun reverseContentText(content: String): String = buildString(content.length) {
    val richContent = readerMarkup.containsMatchIn(content)
    fun appendReversed(start: Int, end: Int) {
        var textStart = start
        var textEnd = end
        if (richContent && (start == 0 || content[start - 1] == '\n' || content[start - 1] == '\r')) {
            // 段落缩进留在边缘，不要插到正文与书评气泡之间。
            while (textStart < textEnd && content[textStart].isWhitespace()) textStart++
            while (textEnd > textStart && content[textEnd - 1].isWhitespace()) textEnd--
        }
        append(content, start, textStart)
        var position = textEnd
        while (position > textStart) {
            val codePoint = content.codePointBefore(position)
            appendCodePoint(mirroredSymbols[codePoint] ?: codePoint)
            position -= Character.charCount(codePoint)
        }
        append(content, textEnd, end)
    }
    var start = 0
    // 富内容也保留段落边界，书评/图片仍挂在原段落；无标记文本整体反转。
    val boundaries = if (richContent) richContentBoundary.findAll(content)
        else emptySequence()
    for (markup in boundaries) {
        appendReversed(start, markup.range.first)
        append(markup.value)
        start = markup.range.last + 1
    }
    appendReversed(start, content.length)
}
