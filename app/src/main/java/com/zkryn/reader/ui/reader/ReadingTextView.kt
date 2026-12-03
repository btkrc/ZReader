/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.ui.reader

import android.content.Context
import android.graphics.Canvas
import android.view.View
import com.zkryn.reader.reader.EpubDecoration
import com.zkryn.reader.reader.SearchMatches
import kotlin.math.ceil

/** 连续滚动只布局当前正文窗口，复用分页的行坐标和绘制路径。 */
internal class ReadingTextView(context: Context) : View(context) {
    var plan = ChineseLayout.Plan(emptyList(), 0f)
        private set
    var ink = 0
        set(value) { if (field != value) { field = value; invalidate() } }
    private var engine: ChineseLayout? = null
    var raw = ""
        private set
    var sourceOffset = 0L
    var searchMatches: SearchMatches? = null
        private set
    private var hitColor = 0

    fun setSearchHits(matches: SearchMatches?, color: Int) {
        if (searchMatches === matches && hitColor == color) return
        searchMatches = matches
        hitColor = color
        invalidate()
    }
    private var continuation = false
    private var headings = emptyList<IntRange>()
    private var decoration: ((Int) -> EpubDecoration?)? = null
    private var measuredWidth = -1

    fun update(engine: ChineseLayout, source: String, continuation: Boolean, headings: List<IntRange>,
        decoration: ((Int) -> EpubDecoration?)?) {
        this.engine = engine
        raw = source
        this.continuation = continuation
        this.headings = headings
        this.decoration = decoration
        measuredWidth = -1
        contentDescription = source
        requestLayout()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val inner = (width - paddingLeft - paddingRight).coerceAtLeast(1)
        if (inner != measuredWidth) {
            val measured = engine?.plan(raw, continuation, headings, inner, decoration = decoration)
                ?: ChineseLayout.Plan(emptyList(), 0f)
            plan = if (decoration != null) measured.centerEpubImages(inner) else measured
            measuredWidth = inner
        }
        setMeasuredDimension(width, ceil(plan.height).toInt() + paddingTop + paddingBottom)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.save()
        canvas.translate(paddingLeft.toFloat(), paddingTop.toFloat())
        plan.draw(canvas, ink)
        searchMatches?.let { plan.drawSearchHits(canvas, raw, sourceOffset, it, hitColor) }
        canvas.restore()
    }
}

/** 只调整独立图片的绘制原点，复用引擎已计算的大小和占行。 */
internal fun ChineseLayout.Plan.centerEpubImages(width: Int): ChineseLayout.Plan = copy(rows = rows.map { row ->
    val run = row.runs.singleOrNull()
    if (run?.shape?.image == null) row else {
        val left = ((width - run.shape.advance) / 2f).coerceAtLeast(0f)
        row.copy(runs = listOf(run.copy(x = left)))
    }
})
