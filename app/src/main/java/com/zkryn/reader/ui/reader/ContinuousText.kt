package com.zkryn.reader.ui.reader

import android.content.Context
import android.view.GestureDetector
import android.view.MotionEvent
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
    private var engine: ChineseLayout? = null
    private var pixelAnchor: Pair<Long, Int>? = null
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
        isVerticalScrollBarEnabled = false
        doOnLayout { post { extend() } }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        taps.onTouchEvent(event)
        return super.dispatchTouchEvent(event)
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
        val layoutPrefs = value.copy(zones = emptyList(), backgroundRgb = null,
            textRgb = null, volumePages = false, keepScreenOn = false)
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
        val layout = engine ?: return
        val start = pages.first().start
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
