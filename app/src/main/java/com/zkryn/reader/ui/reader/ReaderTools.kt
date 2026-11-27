package com.zkryn.reader.ui.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.zkryn.reader.reader.SearchBatch
import kotlinx.coroutines.CancellationException
import kotlin.math.roundToInt

@Composable
internal fun ReaderTools(model: ReaderModel, dialog: String, open: (String) -> Unit,
                         jump: (Long) -> Unit, close: () -> Unit) {
    when (dialog) {
        "阅读工具" -> AlertDialog(onDismissRequest = close, title = { Text("阅读工具") }, text = {
            Column {
                TextButton(onClick = { open("进度") }) { Text("跳转进度") }
                TextButton(onClick = { open("搜索") }) { Text("正文搜索") }
                TextButton(onClick = { open("书签") }) { Text("书签") }
            }
        }, confirmButton = { TextButton(onClick = close) { Text("关闭") } })
        "进度" -> {
            var percent by remember {
                mutableFloatStateOf((100.0 * (model.scrollOffset ?: model.page?.start ?: 0) /
                    model.length.coerceAtLeast(1)).toFloat().coerceIn(0f, 100f))
            }
            AlertDialog(onDismissRequest = close, title = { Text("跳转进度") }, text = {
                Column {
                    if (model.indexing) Text("等目录建立后即可跳转全书进度。")
                    Text("${percent.roundToInt()}%")
                    Slider(percent, { percent = it }, valueRange = 0f..100f,
                        enabled = !model.indexing && model.length > 0)
                }
            }, confirmButton = {
                TextButton(enabled = !model.indexing && model.length > 0, onClick = {
                    jump((model.length * percent.toDouble() / 100).toLong())
                }) { Text("跳转") }
            }, dismissButton = { TextButton(onClick = close) { Text("取消") } })
        }
        "搜索" -> SearchDialog(model, jump, close)
        "书签" -> {
            val bookmarks by remember(model) { model.bookmarks() }.collectAsState(emptyList())
            AlertDialog(onDismissRequest = close, title = { Text("书签") }, text = {
                if (bookmarks.isEmpty()) Text("还没有书签")
                else LazyColumn {
                    items(bookmarks, key = { it.position }) { bookmark ->
                        Row {
                            Text(bookmark.excerpt.ifEmpty { "正文位置 ${bookmark.position}" },
                                Modifier.weight(1f).clickable { jump(bookmark.position) }.padding(vertical = 12.dp),
                                maxLines = 3)
                            TextButton(onClick = { model.removeBookmark(bookmark) }) { Text("删除") }
                        }
                    }
                }
            }, confirmButton = {
                TextButton(onClick = model::addBookmark) { Text("添加当前位置") }
            }, dismissButton = { TextButton(onClick = close) { Text("关闭") } })
        }
    }
}

private data class SearchRequest(val query: String, val start: Long)

@Composable
private fun SearchDialog(model: ReaderModel, jump: (Long) -> Unit, close: () -> Unit) {
    var query by remember { mutableStateOf("") }
    var request by remember { mutableStateOf<SearchRequest?>(null) }
    var results by remember { mutableStateOf<SearchBatch?>(null) }
    var searching by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(request) {
        val current = request ?: return@LaunchedEffect
        searching = true
        failure = null
        results = null
        try {
            results = model.searchBody(current.query, current.start)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            failure = error.localizedMessage ?: "搜索失败"
        } finally {
            searching = false
        }
    }
    AlertDialog(onDismissRequest = close, title = { Text("正文搜索") }, text = {
        Column {
            OutlinedTextField(query, {
                query = it.take(128)
                request = null
                results = null
                failure = null
            }, label = { Text("关键词") }, singleLine = true)
            if (model.indexing) Text("目录建立后可搜索全书。")
            if (searching) LinearProgressIndicator(Modifier.fillMaxWidth())
            failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            results?.let { batch ->
                if (batch.matches.isEmpty()) Text("没有更多匹配")
                LazyColumn(Modifier.heightIn(max = 280.dp)) {
                    items(batch.matches, key = { it.offset }) { match ->
                        Text(match.excerpt, Modifier.fillMaxWidth().clickable { jump(match.offset) }.padding(vertical = 10.dp))
                    }
                    batch.nextOffset?.let { next ->
                        item { TextButton(onClick = { request = SearchRequest(query.trim(), next) }) { Text("下一批结果") } }
                    }
                }
            }
        }
    }, confirmButton = {
        TextButton(enabled = query.isNotBlank() && !searching && !model.indexing, onClick = {
            request = SearchRequest(query.trim(), 0)
        }) { Text("搜索") }
    }, dismissButton = { TextButton(onClick = close) { Text("关闭") } })
}
