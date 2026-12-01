/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.ui.reader

private const val OPENING = "（［｛《〈「『【〔〖〘〚“‘"
private const val CLOSING = "，。！？：；、）］｝》〉」』】〕〗〙〛”’…％"
internal fun keepsPunctuationTogether(text: String, offset: Int): Boolean {
    val before = text.getOrNull(offset - 1) ?: return true
    val after = text.getOrNull(offset) ?: return true
    return before == '\n' || after == '\n' || before !in OPENING && after !in CLOSING
}

internal fun isCompressiblePunctuation(char: Char): Boolean =
    char in "，。！？：；、（）［］《》〈〉「」『』【】〔〕“”’"

internal class BodyProjection(val text: String, private val offsets: IntArray) {
    fun sourceOffset(index: Int): Int = offsets[index]

}

/** 只调整显示用的断行与空行，正文存储和阅读位置仍以原字符偏移为准。 */
internal fun projectBody(raw: String, continuation: Boolean, useCustomIndent: Boolean): BodyProjection {
    val output = StringBuilder(raw.length)
    val offsets = IntArray(raw.length + 1)
    var lineStart = 0
    while (lineStart < raw.length) {
        val newline = raw.indexOf('\n', lineStart)
        val lineEnd = if (newline < 0) raw.length else newline + 1
        var first = lineStart
        while (first < lineEnd && raw[first].isWhitespace()) first++
        if (first == lineEnd) {
            offsets[output.length] = lineEnd
        } else {
            val trimIndent = useCustomIndent && (lineStart > 0 || !continuation)
            val from = if (trimIndent) first else lineStart
            for (index in from until lineEnd) {
                output.append(raw[index])
                offsets[output.length] = index + 1
            }
        }
        lineStart = lineEnd
    }
    return BodyProjection(output.toString(), offsets)
}
