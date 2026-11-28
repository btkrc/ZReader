package com.zkryn.reader.ui.reader

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.*
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.sp
import java.text.BreakIterator
import java.util.Locale

internal fun TextLayoutResult.bodyHeight(paragraphGap: Float): Float {
    val source = layoutInput.text.text
    val separators = (0 until lineCount - 1).count { line ->
        source.getOrNull(getLineEnd(line) - 1) == '\n'
    }
    return size.height + separators * paragraphGap
}

internal data class DrawnLine(val layout: TextLayoutResult, val top: Float)

internal fun pageLines(
    layout: TextLayoutResult, measure: TextMeasurer, style: TextStyle, width: Int,
    height: Int, paragraphGap: Float, letterSpacing: Float,
    lastContinues: Boolean, bottomAlign: Boolean, toSp: (Float) -> Float
): List<DrawnLine> {
    val source = layout.layoutInput.text
    val extra = (height - layout.bodyHeight(paragraphGap)).coerceAtLeast(0f)
    val lineHeight = layout.getLineBottom(0) - layout.getLineTop(0)
    val lineOffset = if (bottomAlign && layout.lineCount >= 4 && extra <= lineHeight)
        extra / (layout.lineCount - 1) else 0f
    val lineStyle = style.copy(lineHeight = androidx.compose.ui.unit.TextUnit.Unspecified)
    val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
    var paragraphs = 0
    return List(layout.lineCount) { line ->
        val start = layout.getLineStart(line)
        val end = layout.getLineEnd(line, visibleEnd = true).coerceAtLeast(start)
        val text = source.subSequence(start, end)
        val endsParagraph = source.text.getOrNull(layout.getLineEnd(line) - 1) == '\n'
        val justifiable = !endsParagraph && (line < layout.lineCount - 1 || lastContinues) &&
            text.text.any { it in '\u2e80'..'\u9fff' || it in '\ud840'..'\ud87f' } &&
            layout.getParagraphDirection(start) == androidx.compose.ui.text.style.ResolvedTextDirection.Ltr
        val constraints = Constraints()
        val natural = measure.measure(text, lineStyle, softWrap = false, constraints = constraints)
        var drawn = natural
        if ((justifiable || natural.size.width > width) && natural.size.width != width) {
            val content = text.text
            iterator.setText(content)
            var from = iterator.first()
            var clusters = 0
            var to = iterator.next()
            while (to != BreakIterator.DONE) {
                if (content[from] != WORD_JOINER && content[from] != '\u3000') clusters++
                from = to
                to = iterator.next()
            }
            if (clusters > 1) {
                var spacing = (width - natural.size.width).toFloat() / clusters
                for (attempt in 0 until 4) {
                    val candidate = measure.measure(text, lineStyle.copy(letterSpacing = toSp(letterSpacing + spacing).sp),
                        softWrap = false, constraints = constraints)
                    if (candidate.size.width <= width &&
                        (drawn.size.width > width || candidate.size.width >= drawn.size.width)) drawn = candidate
                    if (candidate.size.width in (width - 1)..width) break
                    val delta = (width - candidate.size.width).toFloat() / clusters
                    spacing += delta
                    if (!justifiable) spacing = spacing.coerceAtMost(0f)
                }
            }
        }
        val baseline = layout.getLineBaseline(line) + paragraphs * paragraphGap + lineOffset * line
        if (endsParagraph) paragraphs++
        DrawnLine(drawn, baseline - drawn.firstBaseline)
    }
}

internal fun DrawScope.drawPageLines(lines: List<DrawnLine>, color: androidx.compose.ui.graphics.Color) {
    for (line in lines) drawText(line.layout, color = color, topLeft = Offset(0f, line.top))
}
