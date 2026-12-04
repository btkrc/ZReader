/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.ui.reader

import androidx.activity.compose.BackHandler
import androidx.compose.ui.Alignment
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp
import com.zkryn.reader.R
import com.zkryn.reader.ui.theme.LocalNightTheme
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DirectoryPage(model: ReaderModel, close: () -> Unit, jump: (Long) -> Unit) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val anchor = remember { model.scrollOffset ?: model.page?.start ?: 0L }
    val selectedIndex = currentChapterIndex(model.chapters, anchor)
    val chapterState = rememberLazyListState(initialFirstVisibleItemIndex = selectedIndex.coerceAtLeast(0))
    val bookmarkState = rememberLazyListState()
    val night = LocalNightTheme.current
    val volumeBackground = if (night) Color(0xff805300) else Color(0xffffcc57)
    val volumeInk = if (night) Color(0xfffff2cc) else Color(0xff372400)
    LaunchedEffect(selectedIndex) {
        if (selectedIndex >= 0) chapterState.scrollToItem(selectedIndex)
    }
    BackHandler(onBack = close)
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).testTag("contents-tabs").pointerInput(Unit) {
            var distance = 0f
            detectHorizontalDragGestures(onDragStart = { distance = 0f }, onDragEnd = {
                if (distance <= -40.dp.toPx()) tab = 1
                if (distance >= 40.dp.toPx()) tab = 0
            }) { _, delta -> distance += delta }
        }) {
            ReaderListHeader(R.string.contents_title, R.string.exit_contents, close)
            PrimaryTabRow(selectedTabIndex = tab, containerColor = Color.Transparent) {
                Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text(stringResource(R.string.chapter_tab)) })
                Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text(stringResource(R.string.bookmarks)) })
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (tab == 1) BookmarkList(model, bookmarkState, jump)
                else Column(Modifier.fillMaxSize()) {
                    if (model.indexing) Text(stringResource(R.string.indexing_notice), Modifier.padding(horizontal = ReaderListInset))
                    model.indexError?.let { Text(it, Modifier.padding(horizontal = ReaderListInset), color = MaterialTheme.colorScheme.error) }
                    if (model.chapters.isEmpty() && !model.indexing && model.indexError == null) {
                        Text(stringResource(R.string.no_contents), Modifier.padding(horizontal = ReaderListInset))
                    }
                    if (model.chapters.isNotEmpty()) Box(Modifier.weight(1f).fillMaxWidth()) {
                        LazyColumn(Modifier.fillMaxSize().testTag("chapter-list"), state = chapterState,
                            contentPadding = PaddingValues(horizontal = ReaderListInset)) {
                            items(model.chapters, key = { it.offset }) { chapter ->
                                val selected = model.chapters.getOrNull(selectedIndex)?.offset == chapter.offset
                                val colors = MaterialTheme.colorScheme
                                Text(chapter.displayTitle(model.isEpub), Modifier.fillMaxWidth().semantics { this.selected = selected }
                                    .background(when {
                                        chapter.isVolume -> volumeBackground
                                        selected -> colors.secondaryContainer
                                        else -> Color.Transparent
                                    })
                                    .clickable { jump(chapter.offset) }.padding(vertical = 10.dp),
                                    color = when {
                                        chapter.isVolume -> volumeInk
                                        selected -> colors.onSecondaryContainer
                                        else -> colors.onSurface
                                    })
                                HorizontalDivider()
                            }
                        }
                        FastScroll(chapterState, model.chapters.size, stringResource(R.string.chapter_fast_scroll), "chapter-fast-scroll", Modifier.align(Alignment.CenterEnd))
                    }
                }
            }
        }
    }
}

@Composable
internal fun FastScroll(state: LazyListState, count: Int, label: String, tag: String, modifier: Modifier) {
    val scrollable by remember(state) { derivedStateOf { state.canScrollForward || state.canScrollBackward } }
    if (!scrollable || count < 2) return
    var dragging by remember { mutableStateOf(false) }
    var visible by remember { mutableStateOf(false) }
    var settleRequest by remember { mutableIntStateOf(0) }
    LaunchedEffect(dragging, state.isScrollInProgress, settleRequest) {
        if (dragging || state.isScrollInProgress) visible = true
        else if (visible) {
            delay(850)
            visible = false
        }
    }
    val color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .62f)
    val last = count - 1
    var dragProgress by remember { mutableFloatStateOf(0f) }
    val position = if (dragging) dragProgress else if (!state.canScrollForward) 1f else state.firstVisibleItemIndex.toFloat() / last
    Canvas(modifier.width(ReaderListInset).fillMaxHeight().testTag(tag)
        .semantics {
            contentDescription = label
            progressBarRangeInfo = ProgressBarRangeInfo(position, 0f..1f)
            setProgress { value ->
                state.requestScrollToItem((value.coerceIn(0f, 1f) * last).roundToInt())
                visible = true
                settleRequest++
                true
            }
        }
        .pointerInput(state, count) {
            awaitEachGesture {
                // 右侧留白单独处理拖动，避免与列表手势冲突。
                val down = awaitFirstDown(pass = PointerEventPass.Initial)
                if (down.position.x < 0f || down.position.x >= size.width) return@awaitEachGesture
                val thumb = 32.dp.toPx().coerceAtMost(size.height.toFloat())
                val distance = (size.height - thumb).coerceAtLeast(1f)
                var target = -1
                fun seek(y: Float) {
                    dragProgress = ((y - thumb / 2f) / distance).coerceIn(0f, 1f)
                    val index = (dragProgress * last).roundToInt()
                    if (index != target) {
                        target = index
                        state.requestScrollToItem(index)
                    }
                }
                try {
                    do {
                        val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id }
                            ?: break
                        if (!dragging) {
                            if (change.isConsumed) break
                            val delta = change.position - down.position
                            if (abs(delta.x) > viewConfiguration.touchSlop && abs(delta.x) > abs(delta.y)) break
                            if (change.pressed && abs(delta.y) < viewConfiguration.touchSlop) continue
                            dragging = true
                            visible = true
                        }
                        change.consume()
                        seek(change.position.y)
                    } while (change.pressed)
                } finally {
                    dragging = false
                    settleRequest++
                }
            }
        }) {
        if (visible) {
            val thumbHeight = 32.dp.toPx().coerceAtMost(size.height)
            val thumbWidth = 4.dp.toPx()
            drawRoundRect(color, Offset(size.width - thumbWidth - 2.dp.toPx(), position * (size.height - thumbHeight)),
                Size(thumbWidth, thumbHeight), CornerRadius(thumbWidth / 2f))
        }
    }
}
