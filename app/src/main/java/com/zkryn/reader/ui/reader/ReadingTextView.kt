package com.zkryn.reader.ui.reader

import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Build
import android.text.Layout
import android.text.SpannableString
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.LeadingMarginSpan
import android.util.SparseArray
import android.widget.TextView
import kotlin.math.ceil

/** 旧系统以原生行框为准，只补足原生布局缺少的中文逐字对齐。 */
internal class ReadingTextView(context: Context) : TextView(context) {
    private val lines = SparseArray<StaticLayout>()
    private val clip = Rect()
    private var previousLayout: Layout? = null
    private var previousColor = 0

    override fun onDraw(canvas: Canvas) {
        val paragraph = layout
        if (Build.VERSION.SDK_INT >= 35 || paragraph == null) {
            super.onDraw(canvas)
            return
        }
        if (previousLayout !== paragraph || previousColor != currentTextColor) {
            lines.clear()
            previousLayout = paragraph
            previousColor = currentTextColor
        }
        canvas.save()
        canvas.translate(totalPaddingLeft.toFloat(), totalPaddingTop.toFloat())
        canvas.getClipBounds(clip)
        val firstLine = paragraph.getLineForVertical(clip.top)
        val lastLine = paragraph.getLineForVertical(clip.bottom)
        for (line in firstLine..lastLine) {
            val row = lines[line] ?: lineLayout(paragraph, line).also { lines.put(line, it) }
            val left = if (paragraph.getParagraphDirection(line) > 0) paragraph.getParagraphLeft(line)
            else paragraph.getParagraphRight(line) - row.getLineWidth(0).toInt()
            canvas.save()
            canvas.translate(left.toFloat(), (paragraph.getLineBaseline(line) - row.getLineBaseline(0)).toFloat())
            row.draw(canvas)
            canvas.restore()
        }
        canvas.restore()
    }

    private fun lineLayout(paragraph: Layout, line: Int): StaticLayout {
        val start = paragraph.getLineStart(line)
        val end = paragraph.getLineVisibleEnd(line)
        val contents = SpannableString(text.subSequence(start, end))
        for (span in contents.getSpans(0, contents.length, LeadingMarginSpan::class.java)) contents.removeSpan(span)
        val rowPaint = TextPaint(paint).apply { color = currentTextColor }
        val available = paragraph.getParagraphRight(line) - paragraph.getParagraphLeft(line)
        val endsParagraph = text.getOrNull(paragraph.getLineEnd(line) - 1) == '\n' || line == paragraph.lineCount - 1
        val width = Layout.getDesiredWidth(contents, rowPaint)
        val count = contents.count { it != WORD_JOINER && !it.isLowSurrogate() }
        if (!endsParagraph && paragraph.getParagraphDirection(line) > 0 && count > 1 && available > width) {
            val original = rowPaint.letterSpacing
            rowPaint.letterSpacing += (available - width) / (count * rowPaint.textSize)
            val actual = Layout.getDesiredWidth(contents, rowPaint)
            if (actual > available) {
                rowPaint.letterSpacing = (rowPaint.letterSpacing - (actual - available) /
                    (count * rowPaint.textSize)).coerceAtLeast(original)
                if (Layout.getDesiredWidth(contents, rowPaint) > available) rowPaint.letterSpacing = original
            }
        }
        val measured = ceil(Layout.getDesiredWidth(contents, rowPaint)).toInt().coerceAtLeast(1)
        return StaticLayout.Builder.obtain(contents, 0, contents.length, rowPaint, measured + 2)
            .setIncludePad(false).setMaxLines(1).build()
    }
}
