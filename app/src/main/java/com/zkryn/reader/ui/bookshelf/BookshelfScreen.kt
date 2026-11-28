package com.zkryn.reader.ui.bookshelf

import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import com.zkryn.reader.ui.reader.ReaderActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.Image
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zkryn.reader.data.Book
import com.zkryn.reader.data.ShelfEntry
import java.text.Collator
import java.util.Locale

private object LocalDocuments : ActivityResultContracts.OpenMultipleDocuments() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

@Composable
fun BookshelfScreen(model: ShelfModel) {
    val context = LocalContext.current
    fun open(book: Book) {
        context.startActivity(Intent(context, ReaderActivity::class.java).putExtra("bookUri", book.uri))
    }
    val picker = rememberLauncherForActivityResult(LocalDocuments) { files ->
        if (files.isNotEmpty()) model.importFiles(files)
    }
    val sort = model.sort
    var sorting by remember { mutableStateOf(false) }
    var settings by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val books = remember(model.entries, sort) {
        when (sort) {
            ShelfSort.TITLE -> model.entries.sortedWith(compareBy(Collator.getInstance(Locale.CHINA)) { it.book.title })
            ShelfSort.PROGRESS -> model.entries.sortedByDescending { it.book.progress }
            ShelfSort.RECENT -> model.entries
        }
    }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(model.message) {
        model.message?.let {
            snackbar.showSnackbar(it)
            model.message = null
        }
    }
    Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp)) {
            Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("书架", Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium)
                Box {
                    TextButton(onClick = { sorting = true }) { Text("排序") }
                    DropdownMenu(expanded = sorting, onDismissRequest = { sorting = false }) {
                        ShelfSort.entries.forEach { option ->
                            DropdownMenuItem(text = {
                                Text(option.label, color = if (option == sort) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurface)
                            }, onClick = { model.chooseSort(option); sorting = false },
                                modifier = Modifier.semantics { this.selected = option == sort })
                        }
                    }
                }
                TextButton(onClick = { settings = true }) { Text("设置") }
                Button(onClick = { picker.launch(arrayOf("*/*")) }, enabled = !model.busy) { Text("导入书籍") }
            }
            if (model.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (books.isEmpty() && !model.busy) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("书架上还没有书") }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(100.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                    contentPadding = PaddingValues(vertical = 8.dp)
                ) {
                    items(books, key = { it.book.uri }) { entry ->
                        BookTile(entry, onClick = {
                            if (entry.problem == null) open(entry.book) else selected = entry.book.uri
                        }, onLongClick = { selected = entry.book.uri })
                    }
                }
            }
        }
    }
    val entry = books.find { it.book.uri == selected }
    if (entry != null) key(entry.book.uri) {
        BookActions(entry, model, onRead = { open(entry.book) }, onClose = { selected = null })
    }
    if (settings) {
        AlertDialog(
            onDismissRequest = { settings = false },
            title = { Text("全局设置") },
            text = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("启动时继续阅读", Modifier.weight(1f))
                    Switch(model.resumeOnStartup, model::setResumeOnStartup,
                        modifier = Modifier.semantics { contentDescription = "启动时继续阅读" })
                }
            },
            confirmButton = { TextButton(onClick = { settings = false }) { Text("关闭") } }
        )
    }
}

private val coverColors = listOf(Color(0xff37594f), Color(0xff54506b), Color(0xff75533c), Color(0xff405777))

@Composable
private fun BookTile(entry: ShelfEntry, onClick: () -> Unit, onLongClick: () -> Unit) {
    val book = entry.book
    val files = LocalContext.current.filesDir
    val cover by produceState<android.graphics.Bitmap?>(null, book.coverFile) {
        val name = book.coverFile ?: return@produceState
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            android.graphics.BitmapFactory.decodeFile(java.io.File(files, name).path)
        }
    }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        val clickLabel = if (entry.problem == null) "开始阅读" else "查看书籍状态"
        Column(Modifier.combinedClickable(role = Role.Button, onClickLabel = clickLabel,
            onLongClickLabel = "管理书籍", onLongClick = onLongClick, onClick = onClick)) {
            Box(
                Modifier.fillMaxWidth().aspectRatio(0.72f)
                    .background(coverColors[Math.floorMod(book.uri.hashCode(), coverColors.size)], RoundedCornerShape(8.dp))
            ) {
                val image = cover
                if (image != null) Image(image.asImageBitmap(), contentDescription = null,
                    modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                else Box(Modifier.fillMaxSize().padding(12.dp)) {
                    Text(book.title, color = Color.White, maxLines = 4, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleMedium)
                    Text(book.format, Modifier.align(Alignment.BottomStart), color = Color.White, style = MaterialTheme.typography.labelSmall)
                }
            }
            Text(book.title, Modifier.padding(top = 6.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (book.author.isNotBlank()) Text(book.author, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelMedium)
            Text("${book.progress}%", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            entry.problem?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium) }
        }
    }
}

@Composable
private fun BookActions(entry: ShelfEntry, model: ShelfModel, onRead: () -> Unit, onClose: () -> Unit) {
    val book = entry.book
    var action by rememberSaveable { mutableStateOf("") }
    var title by rememberSaveable { mutableStateOf(book.title) }
    fun dismiss() {
        if (action.isEmpty()) onClose() else action = ""
    }
    AlertDialog(
        onDismissRequest = ::dismiss,
        title = { Text(when (action) { "删除" -> "从书架移除？"; "重命名" -> "重命名"; else -> book.title }) },
        text = {
            when (action) {
                "删除" -> Text("将移除《${book.title}》的书架记录，保留原文件。")
                "重命名" -> OutlinedTextField(title, { title = it }, singleLine = true, label = { Text("书架显示名称") })
                else -> Column {
                    if (entry.problem == null) Button(onClick = {
                        onRead()
                        onClose()
                    }) { Text("开始阅读") }
                    entry.problem?.let {
                        Text(it, color = MaterialTheme.colorScheme.error)
                        Text("在书架重新选择本地文件可更新读取授权。", style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = { title = book.title; action = "重命名" }) { Text("重命名") }
                    TextButton(onClick = { action = "删除" }) { Text("从书架移除") }
                }
            }
        },
        confirmButton = {
            if (action.isNotEmpty()) TextButton(
                enabled = action != "重命名" || title.isNotBlank(),
                onClick = {
                    if (action == "删除") model.remove(book) else model.rename(book, title)
                    onClose()
                }
            ) { Text(if (action == "删除") "移除" else "保存") }
        },
        dismissButton = { TextButton(onClick = ::dismiss) { Text(if (action.isEmpty()) "关闭" else "取消") } }
    )
}

