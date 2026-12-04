/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.ui.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.zkryn.reader.R
import com.zkryn.reader.reader.SearchExcerpt

internal val ReaderListInset = 12.dp

@Composable
internal fun ReaderListHeader(title: Int, exit: Int, onExit: () -> Unit, enabled: Boolean = true) {
    Row(Modifier.fillMaxWidth().padding(horizontal = ReaderListInset), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(title), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
        TextButton(onClick = onExit, enabled = enabled) { Text(stringResource(exit)) }
    }
}

@Composable
internal fun BookmarkList(model: ReaderModel, state: LazyListState, jump: (Long) -> Unit) {
    val bookmarks by model.bookmarks.collectAsState()
    if (bookmarks.isEmpty()) Text(stringResource(R.string.no_bookmarks), Modifier.padding(horizontal = ReaderListInset))
    else LazyColumn(Modifier.fillMaxSize().testTag("bookmark-list"), state = state,
        contentPadding = PaddingValues(horizontal = ReaderListInset)) {
        items(bookmarks, key = { it.position }) { bookmark ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(bookmark.excerpt.ifEmpty { stringResource(R.string.body_position, bookmark.position) },
                    Modifier.weight(1f).clickable(enabled = !model.busy) { jump(bookmark.position) }.padding(vertical = 10.dp),
                    maxLines = 3)
                TextButton(onClick = { model.removeBookmark(bookmark) }) { Text(stringResource(R.string.delete)) }
            }
            HorizontalDivider()
        }
    }
}

@Composable
internal fun SearchDialog(model: ReaderModel, listState: LazyListState, jump: (Int) -> Unit, back: () -> Unit, exit: () -> Unit) {
    val results = model.searchResults
    val color = searchInk(MaterialTheme.colorScheme.surface)
    LaunchedEffect(model) { model.prepareSearch() }
    Dialog(onDismissRequest = back, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val keyboard = LocalSoftwareKeyboardController.current
        fun submit() {
            keyboard?.hide()
            model.startSearch()
        }
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding(),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ReaderListHeader(R.string.body_search, R.string.exit_search, { keyboard?.hide(); exit() }, enabled = !model.busy)
                OutlinedTextField(model.searchDraft, model::editSearch, label = { Text(stringResource(R.string.keyword)) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = ReaderListInset).onPreviewKeyEvent { event ->
                        if (event.key == Key.Enter || event.key == Key.NumPadEnter) {
                            if (event.type == KeyEventType.KeyUp) submit()
                            true
                        } else false
                    }, singleLine = true, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { submit() }))
                Row(Modifier.fillMaxWidth().padding(horizontal = ReaderListInset), verticalAlignment = Alignment.CenterVertically) {
                    if (model.searching) {
                        TextButton(onClick = model::cancelSearch) { Text(stringResource(R.string.cancel_search)) }
                        LinearProgressIndicator(Modifier.weight(1f))
                    } else {
                        Button(onClick = ::submit, enabled = model.canStartSearch) {
                            Text(stringResource(R.string.search))
                        }
                        results?.let {
                            Text(stringResource(R.string.search_result_count, it.size), Modifier.padding(start = 12.dp),
                                style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
                if (model.indexing) Text(stringResource(R.string.search_after_index), Modifier.padding(horizontal = ReaderListInset))
                model.searchError?.let { Text(it, Modifier.padding(horizontal = ReaderListInset), color = MaterialTheme.colorScheme.error) }
                if (results != null) {
                    if (results.size == 0) Text(stringResource(R.string.no_more_matches), Modifier.padding(horizontal = ReaderListInset))
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        LazyColumn(Modifier.fillMaxSize().testTag("search-results"), state = listState,
                            contentPadding = PaddingValues(horizontal = ReaderListInset)) {
                            items(results.size, key = { results[it] }) { index ->
                                val offset = results[index]
                                val chapter = model.chapters.getOrNull(currentChapterIndex(model.chapters, offset))
                                val excerpt by produceState<SearchExcerpt?>(null, results, index) {
                                    value = model.searchExcerpt(results, index)
                                }
                                Column(Modifier.fillMaxWidth().testTag("search-match-$index").clickable(enabled = !model.busy) { jump(index) }
                                    .padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(chapter?.displayTitle(model.isEpub) ?: stringResource(R.string.body),
                                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    // 摘要重新异步加载时保持结果行高度，避免恢复列表时滚动偏移变化。
                                    Text(buildAnnotatedString {
                                        excerpt?.let { part ->
                                            append(part.text.substring(0, part.start))
                                            withStyle(SpanStyle(color = color)) { append(part.text.substring(part.start, part.end)) }
                                            append(part.text.substring(part.end))
                                        }
                                    }, style = MaterialTheme.typography.bodyMedium, minLines = 3, maxLines = 3,
                                        overflow = TextOverflow.Ellipsis)
                                }
                                HorizontalDivider()
                            }
                        }
                        FastScroll(listState, results.size, stringResource(R.string.search_fast_scroll), "search-fast-scroll", Modifier.align(Alignment.CenterEnd))
                    }
                }
            }
        }
    }
}

@Composable
internal fun SearchOverlay(modifier: Modifier, content: @Composable () -> Unit) {
    Surface(modifier, color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = .66f),
        shape = MaterialTheme.shapes.medium, content = content)
}

@Composable
internal fun SearchStep(label: Int, index: Int, total: Int, enabled: Boolean, modifier: Modifier, tag: String, move: () -> Unit) {
    SearchOverlay(modifier) {
        TextButton(onClick = move, enabled = enabled, modifier = Modifier.testTag(tag),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(label))
                Text(stringResource(R.string.search_match_number, index + 1, total), style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}
