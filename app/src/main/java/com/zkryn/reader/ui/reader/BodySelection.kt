/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */
package com.zkryn.reader.ui.reader

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.zkryn.reader.R
import com.zkryn.reader.reader.Page
import android.icu.text.BreakIterator
import java.util.Locale

internal data class SelectionCell(val start: Int, val end: Int, val box: Rect, val rowIndex: Int)
internal class BodySelection(val raw: String, val sourceOffset: Long, val cells: List<SelectionCell>, index: Int) {
    var first by mutableIntStateOf(index)
    var last by mutableIntStateOf(index)
    var prefix by mutableStateOf("")
    var suffix by mutableStateOf("")
    var adjusted = false
    var dragging by mutableStateOf(false)
    private var anchor = 0
    private var initialEnd = 0
    private var initial = false
    private var anchorPrefix = ""
    private var anchorSuffix = ""

    fun beginDrag(startHandle: Boolean? = null) {
        dragging = true
        adjusted = true
        initial = startHandle == null
        anchor = if (startHandle == true) last + 1 else first
        initialEnd = last + 1
        anchorPrefix = if (startHandle != true) prefix else ""
        anchorSuffix = if (startHandle != false) suffix else ""
    }

    fun moveDrag(point: Offset) {
        var rowDistance = Float.POSITIVE_INFINITY
        var columnDistance = Float.POSITIVE_INFINITY
        var index = 0
        for (i in cells.indices) {
            val r = cells[i].box
            val dy = if (initial) point.y - point.y.coerceIn(r.top, r.bottom) else point.y - r.bottom
            val dx = kotlin.math.abs(point.x - point.x.coerceIn(r.left, r.right))
            val distance = kotlin.math.abs(dy)
            if (distance < rowDistance || distance == rowDistance && dx < columnDistance) {
                index = i
                rowDistance = distance
                columnDistance = dx
            }
        }
        val boundary = index + if (point.x >= cells[index].box.center.x) 1 else 0
        val fixed = if (initial && boundary < anchor) initialEnd else anchor
        if (boundary == fixed && !initial) {
            val cell = (if (first < fixed) fixed - 1 else fixed).coerceIn(cells.indices)
            first = cell
            last = cell
            prefix = if (first == anchor) anchorPrefix else ""
            suffix = if (last + 1 == initialEnd) anchorSuffix else ""
            return
        }
        first = minOf(fixed, boundary)
        last = (if (initial) maxOf(initialEnd, boundary) else maxOf(fixed, boundary)) - 1
        prefix = if (first == anchor) anchorPrefix else ""
        suffix = if (last + 1 == initialEnd) anchorSuffix else ""
    }

    suspend fun expandInitialWord(context: suspend (Long, Int) -> Page?) {
        val cell = cells[first]
        val hit = sourceOffset + cell.start
        val page = context(hit, cell.end - cell.start) ?: return
        if (adjusted) return
        val offset = (hit - page.start).toInt()
        if (offset !in page.text.indices) return
        val words = BreakIterator.getWordInstance(Locale.SIMPLIFIED_CHINESE)
        words.setText(page.text)
        val end = words.following(offset)
        if (end == BreakIterator.DONE || words.ruleStatus < BreakIterator.WORD_NUMBER) return
        val start = words.previous()
        if (start == BreakIterator.DONE || start == 0 && page.start > 0 ||
            end == page.text.length && page.text.last().isLetterOrDigit() &&
            end - offset >= WORD_CONTEXT) return
        val from = page.start + start - sourceOffset
        val to = page.start + end - sourceOffset
        if (from > cell.start || to < cell.end) return
        val left = cells.indexOfFirst { it.end > from }
        val right = cells.indexOfLast { it.start < to }
        if (left !in 0..first || right !in last..cells.lastIndex) return
        // 页边或视口外的词尾仍属于原始选区，可见手柄落在正文边界。
        val leftEdge = cells[left].start
        val rightEdge = cells[right].end
        if (from < leftEdge) prefix = page.text.substring(start, (sourceOffset + leftEdge - page.start).toInt())
        if (to > rightEdge) suffix = page.text.substring((sourceOffset + rightEdge - page.start).toInt(), end)
        first = left
        last = right
    }
}

internal const val WORD_CONTEXT = 128

// 仅在长按时读取可见行，字符边界沿用排版时的字形簇。
internal fun ChineseLayout.Plan.select(raw: String, x: Float, y: Float, left: Float, top: Float,
    extra: Float, height: Int, sourceOffset: Long): BodySelection? {
    if (rows.isEmpty()) return null
    val cells = ArrayList<SelectionCell>()
    val breaks = BreakIterator.getCharacterInstance(Locale.ROOT)
    for (i in (if (extra == 0f) lineAt(-top) else 0) until rows.size) {
        val row = rows[i]
        val dy = top + i * extra
        if (row.top + dy >= height) break
        if (row.bottom + dy <= 0f) continue
        var cursor = row.start.coerceAtLeast(0)
        for (run in row.runs) {
            val shape = run.shape
            while (cursor < row.end && raw.getOrNull(cursor)?.isWhitespace() == true &&
                !raw.startsWith(shape.text, cursor)) cursor++
            if (!raw.startsWith(shape.text, cursor)) break
            if (shape.image == null && shape.text.isNotEmpty()) {
                breaks.setText(shape.text)
                var a = 0
                var b = breaks.next()
                while (b != BreakIterator.DONE) {
                    fun pos(k: Int) = left + run.x + (shape.layout?.getPrimaryHorizontal(k)
                        ?: if (k == 0) 0f else shape.advance)
                    val xa = pos(a)
                    val xb = pos(b)
                    cells.add(SelectionCell(cursor + a, cursor + b,
                        Rect(minOf(xa, xb), row.top + dy, maxOf(xa, xb), row.bottom + dy), i))
                    a = b
                    b = breaks.next()
                }
            }
            cursor += shape.text.length
        }
    }
    val hit = cells.indexOfFirst { it.box.contains(Offset(x, y)) }
    return if (hit < 0) null else BodySelection(raw, sourceOffset, cells, hit)
}

@Composable
internal fun SelectionLayer(s: BodySelection, ink: Color, close: () -> Unit, search: (String) -> Unit,
    searchReady: Boolean, wordContext: suspend (Long, Int) -> Page?) {
    val context = LocalContext.current
    val first = s.cells[s.first]
    val last = s.cells[s.last]
    val selectedText = s.prefix + s.raw.substring(first.start, last.end) + s.suffix
    var wordReady by remember(s) { mutableStateOf(false) }
    LaunchedEffect(s) {
        s.expandInitialWord(wordContext)
        wordReady = true
    }
    BackHandler { close() }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize()
            .pointerInput(s) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val a = s.cells[s.first].box.bottomLeft
                    val b = s.cells[s.last].box.bottomRight
                    val start = (down.position - a).getDistance() <= (down.position - b).getDistance()
                    val handle = if (start) a else b
                    val onHandle = (down.position - handle).getDistance() <= 32.dp.toPx()
                    var moved = false
                    down.consume()
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.singleOrNull() ?: break
                            if (change.id != down.id || change.isConsumed) break
                            change.consume()
                            val delta = change.position - down.position
                            if (delta.getDistance() >= viewConfiguration.touchSlop) moved = true
                            if (!change.pressed) {
                                if (!moved && !onHandle) close()
                                break
                            }
                            if (moved && onHandle) {
                                if (!s.dragging) s.beginDrag(start)
                                s.moveDrag(handle + delta)
                            }
                        }
                    } finally {
                        s.dragging = false
                    }
                }
            }) {
            val highlight = ink.copy(alpha = .25f)
            val lastIndex = s.last
            var index = s.first
            while (index <= lastIndex) {
                val cell = s.cells[index++]
                val box = cell.box
                var left = box.left
                var right = box.right
                // 同一排版行只绘制一次，覆盖字距间隙，避免挤压处重复叠色。
                while (index <= lastIndex && s.cells[index].rowIndex == cell.rowIndex) {
                    val next = s.cells[index++].box
                    left = minOf(left, next.left)
                    right = maxOf(right, next.right)
                }
                drawRect(highlight, Offset(left, box.top), Size(right - left, box.height))
            }
            drawCircle(ink, 6.dp.toPx(), first.box.bottomLeft)
            drawCircle(ink, 6.dp.toPx(), last.box.bottomRight)
        }
        val density = androidx.compose.ui.platform.LocalDensity.current
        val menuY = with(density) {
            val above = first.box.top.toDp() - 48.dp
            (if (above >= 0.dp) above else last.box.bottom.toDp() + 6.dp).coerceIn(0.dp, (maxHeight - 48.dp).coerceAtLeast(0.dp))
        }
        if (!s.dragging && (wordReady || s.adjusted)) Surface(Modifier.align(Alignment.TopCenter).offset(y = menuY), shape = MaterialTheme.shapes.small, shadowElevation = 2.dp) {
            Row {
                TextButton(onClick = {
                    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(
                        ClipData.newPlainText("", selectedText))
                    close()
                }) { Text(stringResource(android.R.string.copy)) }
                TextButton(enabled = searchReady && selectedText.isNotBlank(), onClick = {
                    close()
                    search(selectedText)
                }) { Text(stringResource(R.string.selection_search)) }
            }
        }
    }
}
