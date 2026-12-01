/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.ui.reader

import android.graphics.Canvas
import android.graphics.Path
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.zkryn.reader.reader.SearchMatches

internal fun searchInk(paper: Color): Color =
    if (paper.luminance() > .3f) Color(0xffb42318) else Color(0xffff8178)

/** 只在已排版的字形上覆盖命中颜色，复用原字距、字形塑形和基线。 */
internal fun ChineseLayout.Plan.drawSearchHits(
    canvas: Canvas, raw: String, offset: Long, matches: SearchMatches, color: Int, extra: Float = 0f
) {
    if (rows.isEmpty() || matches.size == 0 || raw.isEmpty()) return
    val clip = canvas.clipBounds
    val length = matches.query.length
    val firstRow = if (extra == 0f) lineAt(clip.top.toFloat()) else 0
    for (line in firstRow until rows.size) {
        val row = rows[line]
        val dy = line * extra
        if (row.top + dy > clip.bottom) break
        val rowStart = row.start.coerceIn(0, raw.length)
        val rowEnd = row.end.coerceIn(rowStart, raw.length)
        var hit = matches.lowerBound(offset + rowStart - length + 1)
        if (hit >= matches.size || matches[hit] >= offset + rowEnd) continue
        var cursor = rowStart
        for (run in row.runs) {
            val shape = run.shape
            // 段首缩进字符可能已被正文投影移除，用原字形文本校准行首。
            while (cursor < rowEnd && raw[cursor].isWhitespace() &&
                !raw.regionMatches(cursor, shape.text, 0, shape.text.length)) cursor++
            val end = cursor + shape.text.length
            if (end > rowEnd || !raw.regionMatches(cursor, shape.text, 0, shape.text.length)) break
            val startOffset = offset + cursor
            val endOffset = offset + end
            cursor = end
            while (hit < matches.size && matches[hit] + length <= startOffset) hit++
            if (hit >= matches.size || matches[hit] >= endOffset || shape.image != null) continue
            val oldColor = shape.paint.color
            shape.paint.color = color
            val layout = shape.layout
            val baseline = row.baseline + dy
            if (layout == null) {
                canvas.drawText(shape.text, run.x, baseline, shape.paint)
            } else {
                canvas.save()
                canvas.translate(run.x, baseline - layout.getLineBaseline(0))
                if (matches[hit] > startOffset || matches[hit] + length < endOffset) {
                    val clipPath = Path()
                    val selection = Path()
                    var next = hit
                    while (next < matches.size && matches[next] < endOffset) {
                        layout.getSelectionPath((matches[next] - startOffset).coerceAtLeast(0).toInt(),
                            (matches[next] + length - startOffset).coerceAtMost(shape.text.length.toLong()).toInt(), selection)
                        clipPath.addPath(selection)
                        next++
                    }
                    canvas.clipPath(clipPath)
                }
                layout.draw(canvas)
                canvas.restore()
            }
            shape.paint.color = oldColor
        }
    }
}
