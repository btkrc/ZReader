/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.ui.reader

import android.content.Context
import android.util.TypedValue
import android.view.GestureDetector
import android.view.MotionEvent
import android.widget.ScrollView
import androidx.compose.ui.geometry.Offset
import androidx.core.view.doOnLayout
import androidx.core.view.doOnNextLayout
import com.zkryn.reader.R
import com.zkryn.reader.failureText
import com.zkryn.reader.reader.Chapter
import com.zkryn.reader.reader.Page
import com.zkryn.reader.reader.headingRanges
import kotlin.math.roundToInt
import kotlinx.coroutines.*

/** 将相邻正文合并排版，保留首行字符位置，使跨块段落仍能自然换行。 */
internal class ContinuousText(context: Context, private val model: ReaderModel, first: Page,
    searchOffset: Long?, val select: (BodySelection) -> Unit, openMenu: () -> Unit) : ScrollView(context) {
    private val body = ReadingTextView(context)
    private var engine: ChineseLayout? = null
    private var pixelAnchor: Pair<Long, Int>? = null
    private val pages = mutableListOf(first)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var loading = false
    private var layingOut = searchOffset != null
    private var available = model.length
    private var preferences: ReadingPreferences? = null
    private var headings = emptyList<Chapter>()
    private var captured: BodySelection? = null
    private var owner = -1
    private var press = Offset.Zero
    private val touchSlop = android.view.ViewConfiguration.get(context).scaledTouchSlop
    private val taps: GestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(event: MotionEvent): Boolean = true
        override fun onLongPress(event: MotionEvent) {
            val selection = body.plan.select(body.raw, event.x, event.y, body.paddingLeft.toFloat(),
                (body.paddingTop - scrollY).toFloat(), 0f, height, body.sourceOffset)
            if (selection == null) {
                openMenu()
                return
            }
            captured = selection
            owner = event.getPointerId(0)
            press = Offset(event.x, event.y)
            cancelScrollGesture(event)
            parent?.requestDisallowInterceptTouchEvent(true)
            select(selection)
        }
        override fun onSingleTapUp(event: MotionEvent): Boolean {
            if (event.x in width / 3f..width * 2f / 3f && event.y in height / 3f..height * 2f / 3f) {
                openMenu()
                return true
            }
            return false
        }
    })
    private val save = Runnable { model.saveScroll() }

    init {
        addView(body)
        isVerticalScrollBarEnabled = false
        doOnLayout {
            post {
                if (!isAttachedToWindow) return@post
                if (searchOffset != null) {
                    val row = body.plan.rows.firstOrNull { first.start + it.end > searchOffset }
                    if (row != null) scrollTo(0, (body.paddingTop + (row.top + row.bottom - height) / 2f).roundToInt())
                    layingOut = false
                    model.track(topPosition().first)
                }
                extend()
            }
        }
    }

    private fun cancelScrollGesture(event: MotionEvent) {
        val cancel = MotionEvent.obtain(event)
        try {
            cancel.action = MotionEvent.ACTION_CANCEL
            taps.onTouchEvent(cancel)
            super.dispatchTouchEvent(cancel)
        } finally {
            cancel.recycle()
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        captured?.let { selection ->
            val action = event.actionMasked
            if (action == MotionEvent.ACTION_POINTER_DOWN) {
                owner = -1
                selection.dragging = false
            }
            if (action == MotionEvent.ACTION_MOVE && event.pointerCount == 1 && event.getPointerId(0) == owner) {
                val point = Offset(event.x, event.y)
                if (selection.dragging || (point - press).getDistance() >= touchSlop) {
                    if (!selection.dragging) selection.beginDrag()
                    selection.moveDrag(point)
                }
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_DOWN) {
                captured = null
                parent?.requestDisallowInterceptTouchEvent(false)
                selection.dragging = false
            }
            if (action != MotionEvent.ACTION_DOWN) return true
        }
        taps.onTouchEvent(event)
        super.dispatchTouchEvent(event)
        return true
    }

    private fun topPosition(): Pair<Long, Int> {
        val plan = body.plan
        if (plan.rows.isEmpty()) return pages.first().start to 0
        val row = plan.rows[plan.lineAt((scrollY - body.paddingTop).toFloat())]
        return pages.first().start + row.start to (scrollY - body.paddingTop - row.top).roundToInt()
    }

    private fun restore(position: Pair<Long, Int>) {
        layingOut = true
        body.doOnNextLayout {
            val offset = position.first - pages.first().start
            val row = body.plan.rows.firstOrNull { it.end > offset } ?: body.plan.rows.lastOrNull()
            if (row != null) scrollTo(0, body.paddingTop + row.top.roundToInt() + position.second)
            layingOut = false
            post { extend() }
        }
    }

    fun configure(value: ReadingPreferences, color: Int, length: Long, chapters: List<Chapter>, settingsAnchor: Long?) {
        available = length
        body.ink = color
        val layoutPrefs = value.forLayout()
        val chapterChanged = headings !== chapters &&
            headingRanges(headings, pages.first().start, pages.sumOf { it.text.length }) !=
            headingRanges(chapters, pages.first().start, pages.sumOf { it.text.length })
        headings = chapters
        val layoutChanged = preferences != layoutPrefs
        if (layoutChanged || chapterChanged) {
            if (!layingOut && isLaidOut && body.plan.rows.isNotEmpty()) {
                val top = topPosition()
                if (layoutChanged && settingsAnchor != null) {
                    if (pixelAnchor?.first != settingsAnchor) pixelAnchor = settingsAnchor to top.second
                    restore(checkNotNull(pixelAnchor))
                } else restore(top)
            }
            preferences = layoutPrefs
            if (layoutChanged) engine = ChineseLayout(value, sp(value.size), sp(value.tracking), sp(value.lineGap), sp(value.paragraphGap))
            val horizontal = (value.horizontalMargin * resources.displayMetrics.density).roundToInt()
            val density = resources.displayMetrics.density
            body.setPadding(horizontal, (value.topMargin * density).roundToInt(), horizontal,
                (value.bottomMargin * density).roundToInt())
            render()
        }
        post { extend() }
    }

    private fun sp(value: Int): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value.toFloat(), resources.displayMetrics)

    fun setSearchHits(matches: com.zkryn.reader.reader.SearchMatches?, color: Int) = body.setSearchHits(matches, color)

    private fun render() {
        val source = pages.joinToString("") { it.text }
        val layout = engine ?: return
        val start = pages.first().start
        body.sourceOffset = start
        val images = if (model.isEpub) buildMap {
            pages.forEach { putAll(it.images) }
        } else emptyMap()
        body.update(layout, source, !pages.first().paragraphStart, headingRanges(headings, start, source.length),
            model.epubDecorations(start, images))
    }

    override fun onScrollChanged(x: Int, y: Int, oldX: Int, oldY: Int) {
        super.onScrollChanged(x, y, oldX, oldY)
        if (layingOut || body.plan.rows.isEmpty()) return
        pixelAnchor = null
        model.track(topPosition().first)
        removeCallbacks(save)
        postDelayed(save, 250)
        extend()
    }

    private fun extend() {
        if (loading || layingOut || height == 0 || !isAttachedToWindow) return
        val before = scrollY < height && pages.first().start > 0
        val after = body.height - scrollY < height * 2 && pages.last().end < available
        if (!before && !after) return
        loading = true
        scope.launch {
            try {
                val edge = if (before) pages.first().start else pages.last().end
                val piece = model.adjacent(edge, before)
                if (piece.text.isEmpty() || layingOut) return@launch
                val top = topPosition()
                val plan = body.plan
                if (plan.rows.isEmpty()) return@launch
                val bottom = pages.first().start + plan.rows[plan.lineAt((scrollY + height - body.paddingTop).toFloat())].end
                if (before) pages.add(0, piece) else pages.add(piece)
                while (pages.size > 7) {
                    if (!before && pages.first().end < top.first) pages.removeAt(0)
                    else if (before && pages.last().start > bottom) pages.removeAt(pages.lastIndex)
                    else break
                }
                restore(top)
                render()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: Exception) {
                model.error = context.getString(R.string.load_text_failed, context.failureText(failure, R.string.read_file_failed))
            } finally {
                loading = false
            }
        }
    }

    fun turnViewport(forward: Boolean) {
        scrollBy(0, if (forward) height else -height)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(save)
        scope.cancel()
        super.onDetachedFromWindow()
    }
}
