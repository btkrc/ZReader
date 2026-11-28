package com.zkryn.reader.ui.reader

import android.content.Context
import android.graphics.Typeface
import android.graphics.Paint
import android.view.GestureDetector
import android.view.MotionEvent
import android.text.SpannableString
import android.text.Spanned
import android.text.style.LeadingMarginSpan
import android.text.style.LineHeightSpan
import android.text.style.StyleSpan
import android.text.style.ScaleXSpan
import com.zkryn.reader.reader.Chapter
import com.zkryn.reader.reader.headingRanges
import android.util.TypedValue
import android.widget.ScrollView
import androidx.core.view.doOnLayout
import androidx.core.view.doOnNextLayout
import com.zkryn.reader.reader.Page
import kotlinx.coroutines.*
import kotlin.math.roundToInt

/** 将相邻正文合并排版，保留首行字符位置，使跨块段落仍能自然换行。 */
internal class ContinuousText(context: Context, private val model: ReaderModel, first: Page, openMenu: () -> Unit) : ScrollView(context) {
    private val body = ReadingTextView(context)
    private var projection = projectBody(first.text, !first.paragraphStart, false)
    private val pages = mutableListOf(first)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var loading = false
    private var layingOut = false
    private var available = model.length
    private var preferences: ReadingPreferences? = null
    private var headings = emptyList<Chapter>()
    private val taps = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(event: MotionEvent): Boolean = true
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
        body.includeFontPadding = true
        body.breakStrategy = android.text.Layout.BREAK_STRATEGY_SIMPLE
        if (android.os.Build.VERSION.SDK_INT >= 35) {
            body.justificationMode = android.text.Layout.JUSTIFICATION_MODE_INTER_CHARACTER
        }
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            body.lineBreakStyle = android.graphics.text.LineBreakConfig.LINE_BREAK_STYLE_STRICT
            body.lineBreakWordStyle = android.graphics.text.LineBreakConfig.LINE_BREAK_WORD_STYLE_NONE
        }
        body.text = projection.text.ifEmpty { "文件为空" }
        isVerticalScrollBarEnabled = false
        doOnLayout { post { extend() } }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        taps.onTouchEvent(event)
        return super.dispatchTouchEvent(event)
    }

    private fun topPosition(): Pair<Long, Int> {
        val layout = body.layout ?: return pages.first().start to 0
        val line = layout.getLineForVertical(scrollY - body.totalPaddingTop)
        return pages.first().start + projection.sourceOffset(layout.getLineStart(line).coerceAtMost(projection.text.length)) to scrollY - body.totalPaddingTop - layout.getLineTop(line)
    }

    private fun restore(position: Pair<Long, Int>) {
        layingOut = true
        body.doOnNextLayout {
            val layout = body.layout
            val index = projection.displayOffset((position.first - pages.first().start).coerceAtLeast(0).toInt())
            val line = layout.getLineForOffset(index)
            scrollTo(0, body.totalPaddingTop + layout.getLineTop(line) + position.second.coerceIn(0, layout.getLineBottom(line) - layout.getLineTop(line) - 1))
            layingOut = false
            post { extend() }
        }
    }

    fun configure(value: ReadingPreferences, color: Int, length: Long, chapters: List<Chapter>, settingsAnchor: Long?) {
        available = length
        body.setTextColor(color)
        val layoutPrefs = value.copy(zones = emptyList(), eyeComfort = false, backgroundRgb = null,
            textRgb = null, volumePages = false)
        val chapterChanged = headings !== chapters &&
            headingRanges(headings, pages.first().start, pages.sumOf { it.text.length }) !=
            headingRanges(chapters, pages.first().start, pages.sumOf { it.text.length })
        headings = chapters
        val layoutChanged = preferences != layoutPrefs
        if (layoutChanged || chapterChanged) {
            if (!layingOut && isLaidOut && body.layout != null) {
                restore(if (layoutChanged && settingsAnchor != null) settingsAnchor to 0 else topPosition())
            }
            preferences = layoutPrefs
            body.typeface = listOf(Typeface.DEFAULT, Typeface.SANS_SERIF, Typeface.SERIF, Typeface.MONOSPACE)[value.family]
            body.textSize = value.size.toFloat()
            body.letterSpacing = sp(value.tracking) / body.textSize
            body.setLineSpacing(sp(value.lineGap), 1f)
            val horizontal = (value.horizontalMargin * resources.displayMetrics.density).roundToInt()
            val vertical = (value.verticalMargin * resources.displayMetrics.density).roundToInt()
            body.setPadding(horizontal, vertical, horizontal, vertical)
            render()
        }
        post { extend() }
    }

    private fun sp(value: Int): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value.toFloat(), resources.displayMetrics)

    private fun render() {
        val source = pages.joinToString("") { it.text }
        val prefs = preferences ?: return
        projection = projectBody(source, !pages.first().paragraphStart, prefs.indent > 0)
        val text = projection.text.ifEmpty { if (source.isEmpty()) "文件为空" else "" }
        val formatted = SpannableString(text)
        text.forEachIndexed { index, character ->
            if (isCompressiblePunctuation(character)) {
                formatted.setSpan(ScaleXSpan(0.80f), index, index + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        for (range in headingRanges(headings, pages.first().start, source.length)) {
            val from = projection.displayOffset(range.first)
            val to = projection.displayOffset(range.last + 1)
            if (from < to) formatted.setSpan(StyleSpan(Typeface.BOLD), from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        var start = 0
        while (start < text.length) {
            val newline = text.indexOf('\n', start)
            val end = if (newline < 0) text.length else newline + 1
            if (prefs.indent > 0 && (start > 0 || pages.first().paragraphStart)) {
                formatted.setSpan(LeadingMarginSpan.Standard((body.textSize * prefs.indent).roundToInt(), 0),
                    start, end, Spanned.SPAN_PARAGRAPH)
            }
            if (prefs.paragraphGap > 0 && end < text.length) {
                val gap = sp(prefs.paragraphGap).roundToInt()
                formatted.setSpan(LineHeightSpan { _, _, lineEnd, _, _, metrics: Paint.FontMetricsInt ->
                    if (lineEnd >= end) { metrics.descent += gap; metrics.bottom += gap }
                }, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            start = end
        }
        body.text = formatted
        body.requestLayout()
    }

    override fun onScrollChanged(x: Int, y: Int, oldX: Int, oldY: Int) {
        super.onScrollChanged(x, y, oldX, oldY)
        if (layingOut || body.layout == null) return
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
                if (piece.text.isEmpty()) return@launch
                val top = topPosition()
                val layout = body.layout ?: return@launch
                val bottom = pages.first().start + projection.sourceOffset(layout.getLineEnd(
                    layout.getLineForVertical(scrollY + height - body.totalPaddingTop)).coerceAtMost(projection.text.length))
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
                model.error = "正文读取失败：" + failure.localizedMessage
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


