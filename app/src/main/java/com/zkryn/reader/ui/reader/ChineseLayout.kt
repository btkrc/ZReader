/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.ui.reader

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.icu.text.BreakIterator
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.LruCache
import android.graphics.Bitmap
import android.graphics.RectF
import com.zkryn.reader.reader.EpubDecoration
import com.zkryn.reader.reader.EpubStyle
import java.util.Locale
import kotlin.math.ceil

/** 所有坐标均为正文区域内的物理像素，正文偏移为原文 UTF-16 偏移。 */
internal class ChineseLayout(
    val prefs: ReadingPreferences, val size: Float, private val tracking: Float,
    val lineGap: Float, val paragraphGap: Float
) {
    private val normal = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        textSize = size
        typeface = listOf(Typeface.DEFAULT, Typeface.SANS_SERIF, Typeface.SERIF, Typeface.MONOSPACE)[prefs.family]
        letterSpacing = tracking / size
    }
    private val bold = TextPaint(normal).apply { typeface = Typeface.create(normal.typeface, Typeface.BOLD) }
    private val shapes = LruCache<Pair<String, Boolean>, Shape>(768)
    private val epubShapes by lazy { LruCache<Triple<String, Boolean, EpubStyle>, Shape>(256) }
    private val mixed = minOf(size / 8, normal.measureText(" "))
    private val em = TextPaint(normal).apply { letterSpacing = 0f }.measureText("中")
    private val indent = em * prefs.indent
    private val metrics = normal.fontMetrics
    val baselineStep = metrics.descent - metrics.ascent + lineGap

    internal data class Shape(
        val text: String, val paint: TextPaint, val layout: StaticLayout?, val advance: Float,
        val leftSpace: Float, val rightSpace: Float, val above: Float, val below: Float,
        val ink: Int? = null, val image: Bitmap? = null, val punctuationBounds: Rect? = null
    )
    internal data class UnitRun(val from: Int, val end: Int, val text: String, val shape: Shape, val han: Boolean, val western: Boolean)
    internal data class Placed(val shape: Shape, val x: Float)
    internal data class Row(val start: Int, val end: Int, val top: Float, val baseline: Float, val bottom: Float, val runs: List<Placed>)
    internal data class Plan(val rows: List<Row>, val height: Float) {
        fun lineAt(y: Float): Int {
            val found = rows.binarySearchBy(y) { it.top }
            return (if (found >= 0) found else -found - 2).coerceIn(0, rows.lastIndex)
        }
        fun draw(canvas: Canvas, color: Int, extra: Float = 0f) {
            val clip = canvas.clipBounds
            val first = if (extra == 0f && rows.isNotEmpty()) lineAt(clip.top.toFloat()) else 0
            for (index in first until rows.size) {
                val row = rows[index]
                val dy = index * extra
                if (row.top + dy > clip.bottom) break
                for (run in row.runs) {
                    val shape = run.shape
                    val layout = shape.layout
                    val image = shape.image
                    if (image != null) {
                        canvas.drawBitmap(image, null, RectF(run.x, row.baseline + dy - shape.above,
                            run.x + shape.advance, row.baseline + dy), shape.paint)
                        continue
                    }
                    shape.paint.color = shape.ink ?: color
                    if (layout == null) {
                        canvas.drawText(shape.text, run.x, row.baseline + dy, shape.paint)
                        continue
                    }
                    canvas.save()
                    canvas.translate(run.x, row.baseline + dy - layout.getLineBaseline(0))
                    layout.draw(canvas)
                    canvas.restore()
                }
            }
        }
    }

    private fun epubPaint(heavy: Boolean, style: EpubStyle): TextPaint {
        val base = if (heavy || style.bold) bold else normal
        return TextPaint(base).apply {
            if (style.font != null || style.italic) {
                val flags = (if (heavy || style.bold) Typeface.BOLD else Typeface.NORMAL) or
                    (if (style.italic) Typeface.ITALIC else Typeface.NORMAL)
                typeface = Typeface.create(style.font ?: normal.typeface, flags)
            }
            textSize = size * style.sizeScale
            isUnderlineText = style.underline
            isStrikeThruText = style.strike
        }
    }

    private fun shape(text: String, heavy: Boolean, style: EpubStyle? = null): Shape {
        val key = text to heavy
        val styledKey = style?.let { Triple(text, heavy, it) }
        (if (styledKey == null) shapes.get(key) else epubShapes.get(styledKey))?.let { return it }
        val paint = if (style != null) epubPaint(heavy, style) else if (heavy) bold else normal
        val singleHan = text.codePointCount(0, text.length) == 1 &&
            Character.UnicodeScript.of(text.codePointAt(0)) == Character.UnicodeScript.HAN
        val layout = if (singleHan) null else {
            val width = Layout.getDesiredWidth(text, paint)
            StaticLayout.Builder.obtain(text, 0, text.length, paint, ceil(width).toInt().coerceAtLeast(1) + 1)
                .apply { if (android.os.Build.VERSION.SDK_INT >= 28) setUseLineSpacingFromFallbacks(true) }
                .setIncludePad(false).setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE).build()
        }
        val advance = layout?.getLineWidth(0) ?: paint.measureText(text)
        val bounds = Rect()
        paint.getTextBounds(text, 0, text.length, bounds)
        val slack = if (!bounds.isEmpty && text.length == 1 && isCompressiblePunctuation(text[0])) advance / 2 else 0f
        return Shape(text, paint, layout, advance, bounds.left.toFloat().coerceIn(0f, slack),
            (advance - bounds.right).coerceIn(0f, slack),
            maxOf(-metrics.ascent, -(layout?.getLineAscent(0) ?: 0).toFloat(), -bounds.top.toFloat()),
            maxOf(metrics.descent, (layout?.getLineDescent(0) ?: 0).toFloat(), bounds.bottom.toFloat()),
            style?.color,
            punctuationBounds = bounds.takeIf {
                !it.isEmpty && when (Character.getType(text.codePointAt(0))) {
                    Character.OTHER_PUNCTUATION.toInt(), Character.START_PUNCTUATION.toInt(),
                    Character.END_PUNCTUATION.toInt(), Character.INITIAL_QUOTE_PUNCTUATION.toInt(),
                    Character.FINAL_QUOTE_PUNCTUATION.toInt(), Character.DASH_PUNCTUATION.toInt() -> true
                    else -> false
                }
            }
        ).also { if (styledKey == null) shapes.put(key, it) else epubShapes.put(styledKey, it) }
    }

    fun plan(raw: String, continuation: Boolean, headings: List<IntRange>, width: Int, continues: Boolean = false,
        decoration: ((Int) -> EpubDecoration?)? = null, imageHeight: Int = width): Plan {
        val projection = projectBody(raw, continuation, prefs.indent > 0)
        val text = projection.text
        val iterator = BreakIterator.getCharacterInstance(Locale.ROOT).apply { setText(text) }
        val rows = ArrayList<Row>()
        var splitWordEnd = 0
        var top = 0f
        var p = 0
        while (p < text.length) {
            val newline = text.indexOf('\n', p)
            val end = if (newline < 0) text.length else newline
            val paragraphStart = p > 0 || !continuation || raw.indexOf('\n') in 0 until projection.sourceOffset(p)
            val paragraphOffset = projection.sourceOffset(p)
            val originFirst = if (paragraphStart && headings.none { paragraphOffset in it } &&
                decoration?.invoke(paragraphOffset)?.image == null)
                indent.coerceAtMost((width - em).coerceAtLeast(0f)) else 0f
            val units = ArrayList<UnitRun>()
            var i = p
            while (i < end) {
                var j = iterator.following(i)
                val cp = text.codePointAt(i)
                val han = Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN
                val western = !han && Character.isLetterOrDigit(cp)
                val heavy = headings.any { projection.sourceOffset(i) in it }
                val epub = decoration?.invoke(projection.sourceOffset(i))
                val style = epub?.style
                if (western && i >= splitWordEnd) {
                    var k = j
                    while (k < end && Character.isLetterOrDigit(text.codePointAt(k)) &&
                        Character.UnicodeScript.of(text.codePointAt(k)) != Character.UnicodeScript.HAN &&
                        (decoration == null || decoration(projection.sourceOffset(k))?.style == style)) k = iterator.following(k)
                    // 超宽单词按完整字形簇推进，普通单词保留整词塑形。
                    val available = width - if (i == p) originFirst else 0f
                    val paint = if (style != null) epubPaint(heavy, style) else if (heavy) bold else normal
                    if (paint.measureText(text, i, k) <= available) j = k else splitWordEnd = k
                } else if (j < end && (cp == 0x2026 || cp == 0x2014) && text.codePointAt(j) == cp) j = iterator.following(j)
                val token = text.substring(i, j)
                val image = epub?.image
                val shaped = if (image == null) shape(token, heavy, style) else {
                    val scale = minOf(1f, width.toFloat() / image.width, imageHeight.coerceAtLeast(1).toFloat() / image.height)
                    Shape(token, imagePaint, null, image.width * scale, 0f, 0f, image.height * scale, 0f, image = image)
                }
                units.add(UnitRun(i, j, token, shaped, han, western))
                i = j
            }
            var first = 0
            while (first < units.size) {
                val origin = if (first == 0) originFirst else 0f
                fun left(n: Int) = if (n == first) 0f else units[n].shape.leftSpace
                fun advance(n: Int) = units[n].shape.let { it.advance - minOf(it.advance / 2, left(n) + it.rightSpace) }
                fun gap(n: Int): Float {
                    val before = units[n - 1]
                    val after = units[n]
                    val base = tracking + if (before.han && after.western || before.western && after.han) mixed else 0f
                    val inkBefore = before.shape.punctuationBounds ?: return base
                    val inkAfter = after.shape.punctuationBounds ?: return base
                    if (!isCompressiblePunctuation(before.text[0]) && !isCompressiblePunctuation(after.text[0])) return base
                    // 用实际字形边界计算压缩后的净间距，并将补偿计入三处相同的字符推进。
                    val inkGap = advance(n - 1) + left(n - 1) - left(n) + base + inkAfter.left - inkBefore.right
                    return base + (size / 16f - inkGap).coerceAtLeast(0f)
                }
                var x = origin
                var limit = first
                var legal = first
                while (limit < units.size) {
                    val added = advance(limit) + if (limit > first) gap(limit) else 0f
                    if (limit > first && x + added > width) break
                    x += added
                    limit++
                    if (limit == units.size || keepsPunctuationTogether(text, units[limit].from)) legal = limit
                }
                if (limit < units.size && legal > first) limit = legal
                val placed = ArrayList<Placed>()
                var natural = origin
                var slots = 0
                fun expandable(a: UnitRun, b: UnitRun) = (a.han || b.han) && keepsPunctuationTogether(text, b.from) &&
                    !a.text.last().isWhitespace() && !b.text.first().isWhitespace()
                for (n in first until limit) {
                    natural += advance(n)
                    if (n > first) {
                        natural += gap(n)
                        if (expandable(units[n - 1], units[n])) slots++
                    }
                }
                val stretch = if (slots > 0 && (limit < units.size || newline < 0 && continues))
                    ((width - natural) / slots).takeIf { it in 0f..size / 2 } ?: 0f else 0f
                x = origin
                var above = 0f
                var below = 0f
                for (n in first until limit) {
                    val run = units[n]
                    if (n > first) x += gap(n) + if (expandable(units[n - 1], run)) stretch else 0f
                    placed.add(Placed(run.shape, x - left(n)))
                    above = maxOf(above, run.shape.above)
                    below = maxOf(below, run.shape.below)
                    x += advance(n)
                }
                val last = limit == units.size
                val sourceEnd = projection.sourceOffset(if (last && newline >= 0) end + 1 else units[limit - 1].end)
                val baseline = top + above
                rows.add(Row(projection.sourceOffset(units[first].from), sourceEnd, top, baseline, baseline + below, placed))
                top = baseline + below + lineGap + if (last) paragraphGap else 0f
                first = limit
            }
            p = end + 1
        }
        return Plan(rows, rows.lastOrNull()?.bottom ?: 0f)
    }

    private val imagePaint by lazy { TextPaint(Paint.FILTER_BITMAP_FLAG) }
}
