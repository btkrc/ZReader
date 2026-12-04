/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.ui.reader

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import com.zkryn.reader.reader.Page
import com.zkryn.reader.reader.SearchMatches
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

internal data class PageDrawing(val plan: ChineseLayout.Plan, val extra: Float, val volumeTitle: Boolean = false) {
    fun draw(scope: DrawScope, ink: Color, page: Page, matches: SearchMatches?, hitColor: Color) = with(scope) {
        drawIntoCanvas {
            plan.draw(it.nativeCanvas, ink.toArgb(), extra)
            if (matches != null) plan.drawSearchHits(it.nativeCanvas, page.text, page.start, matches, hitColor.toArgb(), extra)
        }
        if (volumeTitle) {
            val width = 48.dp.toPx()
            drawRect(ink.copy(alpha = .25f), Offset((size.width - width) / 2f, plan.height + 16.dp.toPx()),
                Size(width, 1.dp.toPx()))
        }
    }
}

internal data class TurnSheet(val drawing: PageDrawing, val page: Page, val countedPages: List<Long>)

internal class PageTurnMotion(private val scope: CoroutineScope) {
    private data class Frame(val from: TurnSheet, val to: TurnSheet?, val forward: Boolean)

    private var frame by mutableStateOf<Frame?>(null)
    private var progress by mutableFloatStateOf(0f)
    private var settling: Job? = null

    fun reset() {
        settling?.cancel()
        frame = null
    }

    fun drag(from: TurnSheet, to: TurnSheet?, forward: Boolean, progress: Float) {
        settling?.cancel()
        frame = Frame(from, to, forward)
        this.progress = progress.coerceIn(0f, 1f)
    }

    fun reveal(to: TurnSheet, forward: Boolean) {
        frame?.takeIf { it.forward == forward && it.to == null }?.let { frame = it.copy(to = to) }
    }

    fun settle(from: TurnSheet, to: TurnSheet?, forward: Boolean, commit: Boolean, start: Float) {
        drag(from, to, forward, start)
        settling = scope.launch {
            animate(start, if (commit) 1f else 0f, animationSpec = tween(if (commit) 180 else 130)) { value, _ ->
                progress = value
            }
            frame = null
        }
    }

    @Composable
    fun Sheets(
        style: PageTurnAnimation, model: ReaderModel, prefs: ReadingPreferences,
        paper: Color, ink: Color, safePadding: PaddingValues
    ) {
        val moving = frame ?: return
        if (style == PageTurnAnimation.NONE) return
        val sign = if (moving.forward) -1 else 1
        // 像素对齐让平移的两条页边始终拼合。进度变化只更新图层属性。
        val outgoing: (Float) -> Float = { width -> (sign * progress * width).roundToInt().toFloat() }
        val incoming: (Float) -> Float = { width -> outgoing(width) - sign * width }
        Box(Modifier.fillMaxSize().clipToBounds().testTag("reader-turn-window")) {
            if (style == PageTurnAnimation.SLIDE) {
                Sheet(moving.to, model, prefs, paper, ink, safePadding, incoming)
                Sheet(moving.from, model, prefs, paper, ink, safePadding, outgoing)
            } else {
                val displacement = if (moving.forward) outgoing else incoming
                val stationarySheet = if (moving.forward) moving.to else moving.from
                val movingSheet = if (moving.forward) moving.from else moving.to
                Sheet(stationarySheet, model, prefs, paper, ink, safePadding) { 0f }
                Sheet(movingSheet, model, prefs, paper, ink, safePadding, displacement)
                Spacer(Modifier.matchParentSize().drawWithCache {
                    val shadowWidth = 16.dp.toPx()
                    val shadow = Brush.horizontalGradient(
                        listOf(Color.Black.copy(alpha = .18f), Color.Transparent), endX = shadowWidth
                    )
                    onDrawBehind {
                        val edge = size.width + displacement(size.width)
                        val opacity = minOf(1f, progress * 8f, (1f - progress) * 8f)
                        if (opacity > 0f) {
                            translate(left = edge) {
                                drawRect(shadow, size = Size(shadowWidth, size.height), alpha = opacity)
                            }
                        }
                    }
                })
            }
        }
    }

    @Composable
    private fun BoxScope.Sheet(
        sheet: TurnSheet?, model: ReaderModel, prefs: ReadingPreferences, paper: Color, ink: Color,
        safePadding: PaddingValues, displacement: (Float) -> Float
    ) {
        Column(Modifier.matchParentSize().graphicsLayer { translationX = displacement(size.width) }
            .background(paper).clearAndSetSemantics {}.padding(safePadding)) {
            if (sheet != null) {
                Box(Modifier.weight(1f).fillMaxWidth()
                    .padding(start = prefs.horizontalMargin.dp, end = prefs.horizontalMargin.dp,
                        top = prefs.topMargin.dp, bottom = prefs.bottomMargin.dp)) {
                    Canvas(Modifier.fillMaxSize()) {
                        sheet.drawing.draw(this, ink, sheet.page,
                            model.searchResults.takeIf { model.searchOrigin != null }, searchInk(paper))
                    }
                }
                ReaderFooter(model, ink, prefs.horizontalMargin, continuous = false,
                    position = sheet.page.start, end = sheet.page.end, pages = sheet.countedPages)
            }
        }
    }
}
