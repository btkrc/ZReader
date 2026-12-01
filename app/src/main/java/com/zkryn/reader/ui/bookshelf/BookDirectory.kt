/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.ui.bookshelf

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zkryn.reader.R
import com.zkryn.reader.UserMessage
import com.zkryn.reader.data.safRead
import com.zkryn.reader.data.safWrite
import java.io.FileNotFoundException
import java.io.IOException
import java.text.Collator
import java.util.Locale
import org.json.JSONArray

internal object OpenBookTree : ActivityResultContract<Uri?, Pair<Uri, Int>?>() {
    private val picker = ActivityResultContracts.OpenDocumentTree()

    override fun createIntent(context: Context, input: Uri?): Intent =
        picker.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
            .addFlags(safRead or safWrite or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)

    // 从 ActivityResult 中读取系统实际授予的模式。
    override fun parseResult(resultCode: Int, intent: Intent?): Pair<Uri, Int>? =
        if (resultCode == Activity.RESULT_OK) intent?.data?.let { it to (intent.flags and (safRead or safWrite)) } else null
}

internal data class DirectoryLocation(val tree: Uri, val path: List<String> = emptyList()) {
    val documentId: String get() = path.lastOrNull() ?: DocumentsContract.getTreeDocumentId(tree)

    fun encode(): String = JSONArray(listOf(tree.toString()) + path).toString()
}

internal fun decodeDirectoryLocation(value: String?): DirectoryLocation? {
    if (value == null) return null
    return try {
        val saved = JSONArray(value)
        val tree = Uri.parse(saved.getString(0))
        if (!com.zkryn.reader.data.isBookTree(tree)) null
        else DirectoryLocation(tree, (1 until saved.length()).map(saved::getString))
    } catch (_: org.json.JSONException) {
        null
    }
}

internal data class BookDirectoryEntry(val uri: Uri, val id: String, val name: String, val folder: Boolean)
internal data class BookDirectory(val name: String, val entries: List<BookDirectoryEntry>)

internal fun Context.queryBookDirectory(location: DirectoryLocation, visit: () -> Unit = {}): BookDirectory {
    val resolver = contentResolver
    if (resolver.persistedUriPermissions.none { it.uri == location.tree && it.isReadPermission }) {
        throw UserMessage(R.string.folder_reauthorize)
    }
    val directory = DocumentsContract.buildDocumentUriUsingTree(location.tree, location.documentId)
    val name = resolver.query(directory, arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE), null, null, null)
        ?.use { if (it.moveToFirst() && it.getString(1) == Document.MIME_TYPE_DIR) it.getString(0) else null }
        ?: throw UserMessage(R.string.folder_unavailable)
    val children = DocumentsContract.buildChildDocumentsUriUsingTree(location.tree, location.documentId)
    val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS)
    val entries = resolver.query(children, columns, null, null, null)?.use { cursor ->
        buildList<BookDirectoryEntry> {
            while (cursor.moveToNext()) {
                visit()
                val id = cursor.getString(0) ?: continue
                val title = cursor.getString(1) ?: continue
                val folder = cursor.getString(2) == Document.MIME_TYPE_DIR
                if (folder || (cursor.getInt(3) and Document.FLAG_VIRTUAL_DOCUMENT == 0 &&
                        (title.endsWith(".txt", true) || title.endsWith(".epub", true)))) {
                    add(BookDirectoryEntry(DocumentsContract.buildDocumentUriUsingTree(location.tree, id), id, title, folder))
                }
            }
        }
    } ?: throw UserMessage(R.string.list_folder_failed)
    val collator = Collator.getInstance(Locale.CHINA)
    // 子文档列表可能仍有已删除的条目，按树下文档 URI 核验单条记录是否存在。
    val currentEntries = entries.filter { entry ->
        visit()
        try {
            resolver.query(entry.uri, arrayOf(Document.COLUMN_DOCUMENT_ID), null, null, null)
                ?.use { it.moveToFirst() && it.getString(0) == entry.id } == true
        } catch (_: FileNotFoundException) {
            false
        } catch (_: IllegalArgumentException) {
            // 一些提供方在找不到文件时会将子孙关系校验失败作为参数错误返回。
            false
        } catch (_: SecurityException) {
            false
        }
    }
    return BookDirectory(name, currentEntries.sortedWith(compareBy<BookDirectoryEntry> { !it.folder }.thenComparator { a, b ->
        collator.compare(a.name, b.name)
    }))
}

@Composable
internal fun BookDirectoryPicker(model: ShelfModel, authorize: () -> Unit, singleFile: () -> Unit, close: () -> Unit) {
    val location = model.directoryLocation
    val selected = remember(location?.tree) { mutableStateMapOf<Uri, DirectoryLocation>() }
    val listing = model.bookDirectory
    val currentBooks = remember(listing) { listing?.entries.orEmpty().filterNot { it.folder }.map { it.uri }.toSet() }
    val allSelected = currentBooks.isNotEmpty() && currentBooks.all { it in selected }
    LaunchedEffect(location, listing) {
        if (listing != null) {
            selected.keys.filter { selected[it] == location && it !in currentBooks }.forEach(selected::remove)
        }
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.import_books)) },
        text = {
            Column {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = authorize, enabled = !model.directoryBusy) {
                        Text(if (location == null) stringResource(R.string.grant_folder) else stringResource(R.string.change_folder))
                    }
                    TextButton(onClick = singleFile) { Text(stringResource(R.string.pick_single)) }
                }
                model.directoryError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (location?.path?.isNotEmpty() == true) {
                    TextButton(onClick = model::parentDirectory, enabled = !model.directoryBusy) { Text(stringResource(R.string.parent_folder)) }
                }
                if (model.directoryBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (listing != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(listing.name, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f).testTag("book-directory-name"))
                        TextButton(enabled = currentBooks.isNotEmpty() && !model.directoryBusy, onClick = {
                            if (allSelected) currentBooks.forEach(selected::remove)
                            else location?.let { directory -> currentBooks.forEach { selected[it] = directory } }
                        }) { Text(if (allSelected) stringResource(R.string.deselect_all) else stringResource(R.string.select_all)) }
                    }
                    Text(stringResource(R.string.selected_count, selected.size), style = MaterialTheme.typography.labelMedium)
                    if (listing.entries.isEmpty()) Text(stringResource(R.string.empty_folder))
                    LazyColumn(Modifier.heightIn(max = 360.dp)) {
                        items(listing.entries, key = { it.uri.toString() }) { entry ->
                            val checked = selected.containsKey(entry.uri)
                            val action = if (entry.folder) Modifier.clickable(enabled = !model.directoryBusy) {
                                model.openDirectory(entry)
                            } else Modifier.toggleable(checked, enabled = !model.directoryBusy, role = Role.Checkbox) {
                                if (it) location?.let { directory -> selected[entry.uri] = directory }
                                else selected.remove(entry.uri)
                            }
                            Row(Modifier.fillMaxWidth().then(action).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (!entry.folder) Checkbox(checked, onCheckedChange = null)
                                Text(entry.name, Modifier.weight(1f).padding(horizontal = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (entry.folder) Text(stringResource(R.string.folder), style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
        },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            TextButton(enabled = selected.isNotEmpty() && !model.directoryBusy && location != null && listing != null,
                onClick = {
                    location?.let { model.importDirectoryBooks(it.tree, selected.keys.toList()) }
                    close()
                }) { Text(if (selected.isEmpty()) stringResource(R.string.import_action) else stringResource(R.string.import_count, selected.size)) }
        }
    )
}
