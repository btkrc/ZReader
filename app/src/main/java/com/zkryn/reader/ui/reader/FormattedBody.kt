package com.zkryn.reader.ui.reader

import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.unit.sp

private const val OPENING = "（［｛《〈「『【〔〖〘〚“‘"
private const val CLOSING = "，。！？：；、）］｝》〉」』】〕〗〙〛”’…％"
internal fun keepsPunctuationTogether(text: String, offset: Int): Boolean {
    val before = text.getOrNull(offset - 1) ?: return true
    val after = text.getOrNull(offset) ?: return true
    return before == '\n' || after == '\n' || before !in OPENING && after !in CLOSING
}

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
internal fun projectBody(raw: String, continuation: Boolean, useCustomIndent: Boolean): BodyProjection {
    val output = StringBuilder(raw.length)
    val offsets = IntArray(raw.length * 2 + 1)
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
    val projection = projectBody(raw, continuation, prefs.indent > 0)
    val body = projection.text
    if (prefs.indent == 0 && prefs.paragraphGap == 0) {
        val text = buildAnnotatedString {
            append(body)
            for (range in headings) {
                val from = projection.displayOffset(range.first)
                val to = projection.displayOffset(range.last + 1)
                if (from < to) addStyle(SpanStyle(fontWeight = FontWeight.Bold), from, to)
            }
        }
        return FormattedBody(text, projection.offsets)
    }
    val offsets = IntArray(body.length * 3 + 1)
    offsets[0] = projection.sourceOffset(0)
    val text = buildAnnotatedString {
        var start = 0
        while (start < body.length) {
            val newline = body.indexOf('\n', start)
            val end = if (newline < 0) body.length else newline + 1
            val indentation = if (start == 0 && continuation) 0 else prefs.indent
            pushStyle(ParagraphStyle(textIndent = TextIndent((indentation * prefs.size).sp)))
            for (index in start until end) {
                append(body[index])
                offsets[length] = projection.sourceOffset(index + 1)
            }
            pop()
            if (end < body.length && prefs.paragraphGap > 0) {
                pushStyle(ParagraphStyle(lineHeight = prefs.paragraphGap.sp,
                    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)))
                pushStyle(SpanStyle(fontSize = 1.sp, letterSpacing = 0.sp))
                append('\u200b')
                offsets[length] = projection.sourceOffset(end)
                append('\n')
                offsets[length] = projection.sourceOffset(end)
                pop()
                pop()
            }
            start = end
        }
    }
    if (headings.isEmpty()) return FormattedBody(text, offsets)
    val styled = buildAnnotatedString {
        append(text)
        for (range in headings) {
            val from = (0..length).indexOfFirst { offsets[it] >= range.first }
            val to = (from.coerceAtLeast(0)..length).firstOrNull { offsets[it] >= range.last + 1 }
            if (from >= 0 && to != null && to > from) addStyle(SpanStyle(fontWeight = FontWeight.Bold), from, to)
        }
    }
    return FormattedBody(styled, offsets)
}
