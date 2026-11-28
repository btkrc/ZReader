package com.zkryn.reader.ui.reader

import android.content.Context
import android.graphics.Canvas
import android.view.View
import kotlin.math.ceil

/** 连续滚动只布局当前正文窗口，复用分页的行坐标和绘制路径。 */
internal class ReadingTextView(context: Context) : View(context) {
    var plan = ChineseLayout.Plan(emptyList(), 0f)
        private set
    var ink = 0
        set(value) { if (field != value) { field = value; invalidate() } }
    private var engine: ChineseLayout? = null
    private var raw = ""
    private var continuation = false
    private var headings = emptyList<IntRange>()
    private var measuredWidth = -1

    fun update(engine: ChineseLayout, source: String, continuation: Boolean, headings: List<IntRange>) {
        this.engine = engine
        raw = source
        this.continuation = continuation
        this.headings = headings
        measuredWidth = -1
        contentDescription = source
        requestLayout()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val inner = (width - paddingLeft - paddingRight).coerceAtLeast(1)
        if (inner != measuredWidth) {
            plan = engine?.plan(raw, continuation, headings, inner) ?: ChineseLayout.Plan(emptyList(), 0f)
            measuredWidth = inner
        }
        setMeasuredDimension(width, ceil(plan.height).toInt() + paddingTop + paddingBottom)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.save()
        canvas.translate(paddingLeft.toFloat(), paddingTop.toFloat())
        plan.draw(canvas, ink)
        canvas.restore()
    }
}
