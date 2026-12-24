/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader

import com.zkryn.reader.reader.Chapter
import com.zkryn.reader.reader.headingRanges
import com.zkryn.reader.ui.reader.*
import org.junit.Assert.*
import org.junit.Test

class PageTypographyTest {
    @Test fun adjacentPunctuationKeepsAnInkGapAcrossFontsAndLineWidths() {
        val pairs = listOf("’！", "”？", "，。", "《〈", "（“", "……！")
        val raw = pairs.joinToString("") { "山河清风${it}明月长夜" }.repeat(4)
        for (size in listOf(20, 22, 26)) for (family in listOf(0, 2)) {
            val engine = ChineseLayout(ReadingPreferences(family = family, indent = 0), size.toFloat(), 0f, 0f, 0f)
            for (width in listOf(size * 9, size * 120)) {
                val rows = engine.plan(raw, false, emptyList(), width).rows
                assertEquals(raw, rows.flatMap { it.runs }.joinToString("") { it.shape.text })
                val verified = mutableSetOf<String>()
                for (row in rows) for ((a, b) in row.runs.zipWithNext()) {
                    val pair = a.shape.text + b.shape.text
                    if (pair !in pairs) continue
                    val before = android.graphics.Rect()
                    val after = android.graphics.Rect()
                    a.shape.paint.getTextBounds(a.shape.text, 0, a.shape.text.length, before)
                    b.shape.paint.getTextBounds(b.shape.text, 0, b.shape.text.length, after)
                    if (before.isEmpty || after.isEmpty) continue
                    val gap = b.x + after.left - a.x - before.right
                    assertTrue("标点 $pair 字号=$size 字体=$family 宽度=$width 间距=$gap", gap >= size / 16f - .01f)
                    verified.add(pair)
                }
                if (width == size * 120) assertEquals(pairs.toSet(), verified)
            }
        }
    }

    @Test fun txtHeadingStartsAtLeftAndWrapsWithoutChangingBodyIndent() {
        val title = "第一章清风明月山河辽阔"
        val raw = "$title\n　正文开始。"
        val headings = headingRanges(listOf(Chapter(title, 0)), 0, raw.length)
        for (size in 20..26) {
            val engine = ChineseLayout(ReadingPreferences(size = size, indent = 2),
                size.toFloat(), 0f, 0f, 0f)
            for (width in listOf(size * 7, size * 20)) {
                val rows = engine.plan(raw, false, headings, width).rows
                val titleRows = rows.dropLast(1)
                assertEquals(width == size * 7, titleRows.size > 1)
                assertTrue(titleRows.all { it.runs.first().x == 0f && it.runs.all { run -> run.shape.paint.typeface.isBold } })
                assertEquals(title, titleRows.flatMap { it.runs }.joinToString("") { it.shape.text })
                assertEquals(size * 2f, rows.last().runs.first().x, .001f)
                assertEquals(raw.length, rows.last().end)
                assertTrue(rows.zipWithNext().all { (a, b) -> a.end == b.start })
            }
        }
    }

    @Test fun layoutMatrixAndFiniteFallback() {
        val raw = "　汉字ABC与AV，已有 ABC 空格……“好”，（继续）——𠀀 é 👩‍👩‍👧‍👦 https://example.invalid/" +
            "abcdef".repeat(160) + "\n\n正文末行。"
        val breaks = android.icu.text.BreakIterator.getCharacterInstance().apply { setText(raw) }
        for (size in 20..26) for ((family, density, width) in listOf(Triple(0, 2f, 640), Triple(2, 3f, 1100))) {
            val engine = ChineseLayout(ReadingPreferences(size = size, family = family, indent = 2),
                size * density, density, 4 * density, 6 * density)
            for (available in listOf(width, 1)) {
                val plan = engine.plan(raw, false, emptyList(), available)
                assertEquals(raw.length, plan.rows.last().end)
                assertTrue(plan.rows.all { it.end > it.start && breaks.isBoundary(it.start) && breaks.isBoundary(it.end) })
                assertTrue(plan.rows.zipWithNext().all { (a, b) -> a.end == b.start && b.top >= a.bottom })
            }
            val uniform = engine.plan("青山绿水明月清风".repeat(30), false, emptyList(), width)
            val first = uniform.rows.first()
            assertEquals(width.toFloat(), first.runs.last().let { it.x + it.shape.advance }, .05f)
            val next = uniform.rows[1]
            val height = (next.bottom + 1).toInt()
            val cut = uniform.rows.takeWhile { it.bottom <= height }
            assertTrue(cut.isNotEmpty())
            assertTrue(uniform.rows[cut.size].bottom > height)
            val short = ChineseLayout.Plan(cut, cut.last().bottom)
            val extra = short.bottomSpacing(height * 2, engine.baselineStep, true)
            assertEquals(engine.baselineStep * .10f, extra, .01f)
            assertEquals(0f, short.bottomSpacing(height * 2, engine.baselineStep, false), 0f)
            if (size == 22 || size == 23) android.util.Log.i("LayoutMatrix",
                "size=$size family=$family density=$density width=$width baseline=${engine.baselineStep} indent=${first.runs.first().x} extra=$extra")
        }
    }

    @Test fun zeroParagraphGapAndJustificationHaveSeparateMetrics() {
        for (size in 20..26) {
            val prefs = ReadingPreferences(size = size, indent = 2)
            val engine = ChineseLayout(prefs, size.toFloat(), 0f, 4f, 0f)
            val raw = "　开门见山。\n\n　\n“远山如画。”\n" + "山河辽阔。".repeat(40)
            val plan = engine.plan(raw, false, emptyList(), 245)
            assertEquals(raw.length, plan.rows.last().end)
            assertEquals(plan.rows[0].runs.first().x, plan.rows[1].runs.first().x, .001f)
            assertEquals(4f, plan.rows[1].top - plan.rows[0].bottom, .001f)
            assertTrue(plan.rows.zipWithNext().all { (a, b) -> a.end == b.start })
            val height = plan.height.toInt() + 12
            val extra = plan.bottomSpacing(height, engine.baselineStep, true)
            assertTrue(extra > 0 && extra <= engine.baselineStep * .1f)
            assertEquals(0f, plan.bottomSpacing(height, engine.baselineStep, false), .001f)
        }
    }
}
