package com.zkryn.reader.ui.reader

import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextGeometricTransform

private const val OPENING = "（［｛《〈「『【〔〖〘〚“‘"
private const val CLOSING = "，。！？：；、）］｝》〉」』】〕〗〙〛”’…％"
internal fun keepsPunctuationTogether(text: String, offset: Int): Boolean {
    val before = text.getOrNull(offset - 1) ?: return true
    val after = text.getOrNull(offset) ?: return true
    return before == '\n' || after == '\n' || before !in OPENING && after !in CLOSING
}

internal fun isCompressiblePunctuation(char: Char): Boolean =
    char in "，。！？：；、（）［］《》〈〉「」『』【】〔〕“”’"

internal const val WORD_JOINER = '\u2060'

internal class BodyProjection(val text: String, internal val offsets: IntArray) {
    fun sourceOffset(index: Int): Int = offsets[index]

    fun displayOffset(source: Int): Int {
        var lo = 0
        var hi = text.length
        while (lo < hi) {
            val mid = (lo + hi) / 2
            if (offsets[mid] < source) lo = mid + 1 else hi = mid
        }
        return lo
    }
}

/** 只调整显示用的断行与空行，正文存储和阅读位置仍以原字符偏移为准。 */
internal fun projectBody(raw: String, continuation: Boolean, useCustomIndent: Boolean, indentChars: Int = 0): BodyProjection {
    val output = StringBuilder(raw.length)
    val offsets = IntArray(raw.length * (2 + indentChars) + 1)
    var lineStart = 0
    while (lineStart < raw.length) {
        val newline = raw.indexOf('\n', lineStart)
        val lineEnd = if (newline < 0) raw.length else newline + 1
        var first = lineStart
        while (first < lineEnd && raw[first].isWhitespace()) first++
        if (first == lineEnd && newline >= 0) {
            offsets[output.length] = lineEnd
        } else {
            val trimIndent = useCustomIndent && (lineStart > 0 || !continuation)
            val from = if (trimIndent) first else lineStart
            if (trimIndent && from < lineEnd) repeat(indentChars) {
                output.append('\u3000')
                offsets[output.length] = from
            }
            for (index in from until lineEnd) {
                val character = raw[index]
                val previous = raw.getOrNull(index - 1)
                if (index > from && previous != null && !character.isWhitespace() &&
                    !previous.isWhitespace() && (character in CLOSING || previous in OPENING)) {
                    output.append(WORD_JOINER)
                    offsets[output.length] = index
                }
                output.append(character)
                offsets[output.length] = index + 1
            }
        }
        lineStart = lineEnd
    }
    return BodyProjection(output.toString(), offsets)
}

internal data class FormattedBody(val text: AnnotatedString, val offsets: IntArray) {
    fun offset(index: Int): Int = offsets[index]
}

internal fun formatBody(raw: String, prefs: ReadingPreferences, continuation: Boolean, headings: List<IntRange> = emptyList()): FormattedBody {
    val projection = projectBody(raw, continuation, prefs.indent > 0, prefs.indent)
    val text = buildAnnotatedString {
        append(projection.text)
        projection.text.forEachIndexed { index, character ->
            if (isCompressiblePunctuation(character)) {
                addStyle(SpanStyle(textGeometricTransform = TextGeometricTransform(scaleX = 0.80f)), index, index + 1)
            }
        }
        for (range in headings) {
            val from = projection.displayOffset(range.first)
            val to = projection.displayOffset(range.last + 1)
            if (from < to) addStyle(SpanStyle(fontWeight = FontWeight.Bold), from, to)
        }
    }
    return FormattedBody(text, projection.offsets)
}
