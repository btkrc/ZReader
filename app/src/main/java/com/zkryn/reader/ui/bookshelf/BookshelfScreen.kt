/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.ui.bookshelf

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.zkryn.reader.R
import com.zkryn.reader.data.Book
import com.zkryn.reader.data.ShelfEntry
import com.zkryn.reader.ui.SettingWithSeparator
import com.zkryn.reader.ui.reader.ReaderActivity
import com.zkryn.reader.ui.theme.LocalNightTheme
import com.zkryn.reader.ui.theme.LocalThemeMode
import com.zkryn.reader.ui.theme.ThemeMode
import java.text.Collator
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private object LocalBackgroundImage : ActivityResultContracts.OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

private object AuthorizeLocalDocument : ActivityResultContract<Uri?, Pair<Uri?, Boolean>>() {
    private val document = ActivityResultContracts.OpenDocument()

    override fun createIntent(context: Context, input: Uri?): Intent =
        document.createIntent(context, arrayOf("*/*")).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            .apply {
                if (input?.scheme == "content") putExtra(DocumentsContract.EXTRA_INITIAL_URI, input)
            }

    override fun parseResult(resultCode: Int, intent: Intent?): Pair<Uri?, Boolean> =
        document.parseResult(resultCode, intent) to
            ((intent?.flags ?: 0) and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0)
}

@Composable
internal fun BookshelfScreen(model: ShelfModel, backup: BackupModel, showLoadingIndicator: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var opening by remember { mutableStateOf(false) }
    var relinking by rememberSaveable { mutableStateOf<String?>(null) }
    fun open(book: Book) {
        if (opening || model.busy) return
        opening = true
        scope.launch {
            try {
                val entry = model.sourceStatus(book.uri)
                when {
                    entry == null -> model.message = context.getString(R.string.book_not_on_shelf)
                    entry.canRelink -> relinking = book.uri
                    entry.problem != null -> model.message = entry.problem
                    else -> context.startActivity(Intent(context, ReaderActivity::class.java).putExtra("bookUri", book.uri))
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                model.message = context.getString(R.string.source_temporary)
            } finally {
                opening = false
            }
        }
    }
    var importing by rememberSaveable { mutableStateOf(false) }
    val treePicker = rememberLauncherForActivityResult(OpenBookTree) { result ->
        result?.let { (tree, modes) -> model.authorizeBookDirectory(tree, modes) }
    }
    val singlePicker = rememberLauncherForActivityResult(AuthorizeLocalDocument) { (uri, allowWrite) ->
        if (uri != null) {
            importing = false
            model.importFiles(listOf(uri), allowWrite)
        }
    }
    val sort = model.sort
    var settings by rememberSaveable { mutableStateOf(false) }
    var infoPage by rememberSaveable { mutableStateOf<InfoPage?>(null) }
    var backupPage by rememberSaveable { mutableStateOf(false) }
    var invalidConfirmation by remember { mutableStateOf<Set<String>?>(null) }
    LaunchedEffect(backup.revision) { if (backup.revision > 0) model.refresh() }
    val settingsScroll = key(settings) { rememberScrollState() }
    val imagePicker = rememberLauncherForActivityResult(LocalBackgroundImage) { uri ->
        if (uri != null) model.changeBackground(uri)
    }
    var maskPreview by remember(model.backgroundMask) { mutableStateOf<Int?>(null) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingRelink by rememberSaveable { mutableStateOf<String?>(null) }
    var associationFromShelf by rememberSaveable { mutableStateOf(false) }
    val associateDirectoryPicker = rememberLauncherForActivityResult(ReadBookTree) { grant ->
        if (grant == null) associationFromShelf = false else backup.associate(grant.first, grant.second)
    }
    val relinkPicker = rememberLauncherForActivityResult(AuthorizeLocalDocument) { (uri, allowWrite) ->
        val bookUri = pendingRelink
        pendingRelink = null
        if (uri != null && bookUri != null) model.relink(bookUri, uri, allowWrite)
    }
    var pendingDelete by rememberSaveable { mutableStateOf<String?>(null) }
    val deletePicker = rememberLauncherForActivityResult(AuthorizeLocalDocument) { (uri, allowWrite) ->
        val bookUri = pendingDelete
        pendingDelete = null
        if (uri != null && bookUri != null) model.deleteAuthorizedSource(bookUri, uri, allowWrite)
    }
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
        Box(Modifier.fillMaxSize()) {
            val bitmap = model.backgroundFile?.let { file ->
                key(file) {
                    val loaded by produceState<android.graphics.Bitmap?>(null, file) { value = model.loadBackground(file) }
                    loaded
                }
            }
            val colors = MaterialTheme.colorScheme
            val content = Modifier.fillMaxSize().padding(padding)
            val panel = if (bitmap != null) {
                Image(bitmap.asImageBitmap(), null, Modifier.matchParentSize().testTag("shelf-background"),
                    contentScale = ContentScale.Crop)
                val shape = RoundedCornerShape(16.dp)
                val transparency = (maskPreview ?: model.backgroundMask) / 100f
                val minimumAlpha = if (LocalNightTheme.current) 0.46f else 0.36f
                content.padding(8.dp).testTag("shelf-panel").clip(shape)
                    .background(colors.surface.copy(alpha = 1f - transparency * (1f - minimumAlpha)))
                    .border(1.dp, colors.outlineVariant.copy(alpha = 0.32f), shape)
                    .padding(horizontal = 8.dp)
            } else content.padding(horizontal = 16.dp)
            Column(panel) {
                ShelfToolbar(sort, model::chooseSort, !model.busy, { importing = true }, { settings = true },
                    onPanel = bitmap != null)
                if (model.busy && showLoadingIndicator) {
                    LinearProgressIndicator(Modifier.fillMaxWidth().testTag("shelf-loading"))
                }
                if (books.isEmpty() && !model.busy) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text(stringResource(R.string.bookshelf_empty)) }
                } else {
                    val typography = MaterialTheme.typography
                    val measurer = rememberTextMeasurer()
                    val density = LocalDensity.current
                    val titleHeight = with(density) { measurer.measure("文Ag", typography.bodyMedium).size.height.toDp() }
                    BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                        val columns = GridCells.Adaptive(100.dp)
                        val gap = 14.dp
                        val widthPx = with(density) { maxWidth.roundToPx() }
                        val gapPx = with(density) { gap.roundToPx() }
                        // 网格会把余数像素分给部分列，封面使用同一个高度。
                        val cellWidth = with(columns) { density.calculateCrossAxisCellSizes(widthPx, gapPx).min() }
                        val cardWidth = with(density) { cellWidth.toDp() }
                        val coverHeight = with(density) { (cellWidth / 0.72f).roundToInt().toDp() }
                        LazyVerticalGrid(
                            columns = columns,
                            modifier = Modifier.fillMaxSize().testTag("shelf-grid"),
                            horizontalArrangement = Arrangement.spacedBy(gap),
                            verticalArrangement = Arrangement.spacedBy(18.dp),
                            contentPadding = PaddingValues(vertical = 8.dp)
                        ) {
                            items(books, key = { it.book.uri }) { entry ->
                                Box(contentAlignment = Alignment.TopCenter) {
                                    BookTile(entry, cardWidth, coverHeight, titleHeight,
                                        onClick = { open(entry.book) }, onLongClick = { selected = entry.book.uri })
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (importing) {
        LaunchedEffect(model) { model.loadBookDirectory() }
        var refreshOnResume by remember { mutableStateOf(false) }
        LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { refreshOnResume = true }
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
            if (refreshOnResume) {
                refreshOnResume = false
                model.loadBookDirectory()
            }
        }
        BookDirectoryPicker(model, authorize = { treePicker.launch(model.directoryLocation?.tree) },
            singleFile = { singlePicker.launch(model.directoryLocation?.tree) }, close = { importing = false })
    }
    val entry = books.find { it.book.uri == selected }
    if (entry != null) key(entry.book.uri) {
        BookActions(entry, model, onRead = { open(entry.book) }, onClose = { selected = null })
    }
    books.find { it.book.uri == relinking }?.book?.let { book ->
        AlertDialog(
            onDismissRequest = { relinking = null },
            title = { Text(stringResource(R.string.relink_source)) },
            text = { Text(stringResource(R.string.relink_prompt, book.title, book.format)) },
            confirmButton = {
                TextButton(onClick = {
                    relinking = null
                    pendingRelink = book.uri
                    relinkPicker.launch(book.fileUri)
                }) { Text(stringResource(R.string.relink_file_action)) }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { relinking = null }) { Text(stringResource(R.string.cancel)) }
                    TextButton(enabled = !backup.busy, onClick = {
                        relinking = null
                        associationFromShelf = true
                        backup.associateFromSavedDirectory { associateDirectoryPicker.launch(null) }
                    }) { Text(stringResource(R.string.relink_folder_action)) }
                }
            }
        )
    }
    if (associationFromShelf && (backup.busy || backup.result != null || backup.message != null)) {
        fun closeAssociation() {
            backup.cancel()
            associationFromShelf = false
        }
        AlertDialog(
            onDismissRequest = ::closeAssociation,
            title = { Text(stringResource(R.string.backup_associate)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (backup.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    backup.result?.let {
                        Text(stringResource(R.string.backup_association_result, it.linked, it.remaining, it.ambiguous, it.unreadable))
                    }
                    backup.message?.let { Text(it) }
                }
            },
            confirmButton = { TextButton(onClick = ::closeAssociation) {
                Text(stringResource(if (backup.busy) R.string.cancel else R.string.close))
            } },
            dismissButton = {
                if (!backup.busy) TextButton(onClick = { associateDirectoryPicker.launch(null) }) {
                    Text(stringResource(R.string.change_folder))
                }
            }
        )
    }
    model.sourceToAuthorize?.let { book ->
        AlertDialog(
            onDismissRequest = model::dismissSourceAuthorization,
            title = { Text(stringResource(R.string.delete_access_required)) },
            text = { Text(stringResource(R.string.delete_access_prompt, book.title)) },
            confirmButton = {
                TextButton(onClick = {
                    model.dismissSourceAuthorization()
                    pendingDelete = book.uri
                    deletePicker.launch(book.fileUri)
                }) { Text(stringResource(R.string.choose_and_delete)) }
            },
            dismissButton = { TextButton(onClick = model::dismissSourceAuthorization) { Text(stringResource(R.string.cancel)) } }
        )
    }
    if (settings) {
        AlertDialog(
            onDismissRequest = { maskPreview = null; settings = false },
            title = { Text(stringResource(R.string.global_settings)) },
            text = {
                LaunchedEffect(model) { model.loadCacheSize() }
                Column(Modifier.testTag("global-settings-content").verticalScroll(settingsScroll)) {
                    SettingWithSeparator(spacing = 8.dp) {
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .toggleable(model.resumeOnStartup, role = Role.Switch, onValueChange = model::setResumeOnStartup)
                            .semantics { contentDescription = context.getString(R.string.resume_on_launch) },
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.resume_on_launch), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                            Switch(checked = model.resumeOnStartup, onCheckedChange = null)
                        }
                    }
                    SettingWithSeparator(spacing = 8.dp) {
                        Column {
                            Text(stringResource(R.string.app_theme), style = MaterialTheme.typography.titleSmall)
                            val currentMode = LocalThemeMode.current
                            for (mode in ThemeMode.entries) {
                                Row(Modifier.fillMaxWidth().padding(start = 12.dp).heightIn(min = 48.dp)
                                    .selectable(mode == currentMode, role = Role.RadioButton, onClick = { model.chooseTheme(mode) }),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    RadioButton(selected = mode == currentMode, onClick = null)
                                    Text(stringResource(mode.label), Modifier.padding(start = 12.dp))
                                }
                            }
                        }
                    }
                    SettingWithSeparator(spacing = 8.dp) {
                        Column {
                            Text(stringResource(R.string.shelf_background), style = MaterialTheme.typography.titleSmall)
                            Row(Modifier.padding(start = 4.dp)) {
                                TextButton(enabled = !model.changingBackground, onClick = { imagePicker.launch(arrayOf("image/*")) }) {
                                    Text(if (model.backgroundFile == null) stringResource(R.string.choose_image) else stringResource(R.string.change_image))
                                }
                                if (model.backgroundFile != null) {
                                    TextButton(enabled = !model.changingBackground, onClick = { model.changeBackground(null) }) {
                                        Text(stringResource(R.string.remove_image))
                                    }
                                }
                            }
                            if (model.backgroundFile != null) {
                                Text(stringResource(R.string.mask_value, maskPreview ?: model.backgroundMask))
                                Slider((maskPreview ?: model.backgroundMask).toFloat(), { maskPreview = it.roundToInt() },
                                    valueRange = 0f..100f, onValueChangeFinished = {
                                        maskPreview?.let(model::setBackgroundMask)
                                    }, modifier = Modifier.semantics { contentDescription = context.getString(R.string.mask_opacity) })
                            }
                            model.appearanceError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        }
                    }
                    SettingWithSeparator(spacing = 8.dp) {
                        Column {
                            Text(stringResource(R.string.reader_cache), style = MaterialTheme.typography.titleSmall)
                            model.cacheBytes?.let { bytes ->
                                Text(stringResource(R.string.reader_cache_size, android.text.format.Formatter.formatFileSize(context, bytes)))
                            }
                            TextButton(onClick = model::clearReaderCache, enabled = !model.clearingCache,
                                modifier = Modifier.padding(start = 4.dp)) {
                                Text(stringResource(if (model.clearingCache) R.string.reader_cache_clearing else R.string.reader_cache_clear))
                            }
                        }
                    }
                    SettingWithSeparator(spacing = 8.dp) {
                        SettingsEntry(R.string.backup_title, onClick = { backupPage = true })
                    }
                    SettingWithSeparator(spacing = 8.dp) {
                        val invalid = model.entries.filter { it.invalidSource }
                        SettingsEntry(R.string.backup_clear_invalid, enabled = invalid.isNotEmpty() && !model.busy) {
                            invalidConfirmation = invalid.map { it.book.uri }.toSet()
                        }
                    }
                    SettingsEntry(R.string.about, onClick = { infoPage = InfoPage.ABOUT })
                }
            },
            confirmButton = { TextButton(onClick = { maskPreview = null; settings = false }) { Text(stringResource(R.string.close)) } }
        )
        invalidConfirmation?.let { keys ->
            AlertDialog(onDismissRequest = { invalidConfirmation = null },
                title = { Text(stringResource(R.string.backup_clear_invalid)) },
                text = { Text(stringResource(R.string.backup_invalid_confirm, keys.size)) },
                confirmButton = { TextButton(onClick = { invalidConfirmation = null; model.clearInvalid(keys) }) {
                    Text(stringResource(R.string.remove))
                } }, dismissButton = { TextButton(onClick = { invalidConfirmation = null }) {
                    Text(stringResource(R.string.cancel))
                } })
        }
        if (backupPage) BackupPage(backup) { backupPage = false }
        // 信息页覆盖原设置窗口，以保留弹窗和滚动状态。
        infoPage?.let { page ->
            AboutPage(page, navigate = { infoPage = it }, back = {
                infoPage = if (page == InfoPage.ABOUT) null else InfoPage.ABOUT
            })
        }
    }
}

@Composable
private fun SettingsEntry(label: Int, enabled: Boolean = true, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(label), style = MaterialTheme.typography.titleSmall,
            color = if (enabled) MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.onSurface.copy(alpha = .38f))
    }
}

@Composable
private fun ShelfToolbar(
    sort: ShelfSort,
    chooseSort: (ShelfSort) -> Unit,
    canImport: Boolean,
    openImport: () -> Unit,
    openSettings: () -> Unit,
    onPanel: Boolean
) {
    val title = stringResource(R.string.bookshelf)
    val sortLabel = stringResource(R.string.sort)
    val settingsLabel = stringResource(R.string.settings)
    val importLabel = stringResource(R.string.shelf_import)
    val titleStyle = MaterialTheme.typography.headlineSmall
    val labelStyle = MaterialTheme.typography.labelLarge
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val actionSize = 48.dp
    val titleGap = 8.dp
    val actionPadding = 8.dp
    val importPadding = 12.dp
    val titleWidth = with(density) { measurer.measure(title, titleStyle, softWrap = false).size.width.toDp() }
    fun labelWidth(label: String) = with(density) {
        measurer.measure(label, labelStyle, softWrap = false).size.width.toDp()
    }
    val sortWidth = maxOf(actionSize, labelWidth(sortLabel) + actionPadding * 2 + 1.dp)
    val settingsWidth = maxOf(actionSize, labelWidth(settingsLabel) + actionPadding * 2 + 1.dp)
    val importWidth = maxOf(58.dp, labelWidth(importLabel) + importPadding * 2 + 1.dp)
    val actionColor = if (onPanel) MaterialTheme.colorScheme.onSurface else Color.Unspecified
    var sorting by remember { mutableStateOf(false) }

    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        val titleSpace = titleWidth + titleGap
        val icons = titleSpace + sortWidth + settingsWidth + importWidth > maxWidth
        val actionsWidth = (if (icons) actionSize * 2 else sortWidth + settingsWidth) + importWidth
        val actions: @Composable () -> Unit = {
            Box {
                ShelfToolbarAction(sortLabel, R.drawable.ic_shelf_sort, icons, sortWidth, actionPadding, actionColor) { sorting = true }
                DropdownMenu(expanded = sorting, onDismissRequest = { sorting = false }) {
                    ShelfSort.entries.forEach { option ->
                        DropdownMenuItem(text = {
                            Text(stringResource(option.label), color = if (option == sort) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurface)
                        }, onClick = { chooseSort(option); sorting = false },
                            modifier = Modifier.semantics { this.selected = option == sort })
                    }
                }
            }
            ShelfToolbarAction(settingsLabel, R.drawable.ic_shelf_settings, icons, settingsWidth, actionPadding, actionColor, openSettings)
            Button(onClick = openImport, enabled = canImport, modifier = Modifier.width(importWidth),
                contentPadding = PaddingValues(horizontal = importPadding)) { Text(importLabel) }
        }
        if (titleSpace + actionsWidth <= maxWidth) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f).padding(end = titleGap), style = titleStyle)
                actions()
            }
        } else {
            Column {
                Text(title, style = titleStyle)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically) { actions() }
            }
        }
    }
}

@Composable
private fun ShelfToolbarAction(label: String, icon: Int, compact: Boolean, width: Dp, padding: Dp,
    color: Color, click: () -> Unit) {
    if (compact) {
        IconButton(onClick = click, modifier = Modifier.size(48.dp),
            colors = IconButtonDefaults.iconButtonColors(contentColor = color)) {
            Icon(painterResource(icon), contentDescription = label)
        }
    } else {
        TextButton(onClick = click, modifier = Modifier.width(width),
            colors = ButtonDefaults.textButtonColors(contentColor = color),
            contentPadding = PaddingValues(horizontal = padding)) { Text(label) }
    }
}

private val coverColors = listOf(Color(0xff37594f), Color(0xff54506b), Color(0xff75533c), Color(0xff405777))

@Composable
private fun BookTile(entry: ShelfEntry, cardWidth: Dp, coverHeight: Dp, titleHeight: Dp,
    onClick: () -> Unit, onLongClick: () -> Unit) {
    val book = entry.book
    val files = LocalContext.current.filesDir
    val cover by produceState<android.graphics.Bitmap?>(null, book.coverFile) {
        val name = book.coverFile ?: return@produceState
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            android.graphics.BitmapFactory.decodeFile(java.io.File(files, name).path)
        }
    }
    val shape = RoundedCornerShape(8.dp)
    val colors = MaterialTheme.colorScheme
    val titleBackground = colors.surface.copy(alpha = if (LocalNightTheme.current) 0.86f else 0.80f)
    Column(
        Modifier.width(cardWidth).testTag("shelf-book-tile")
            .combinedClickable(role = Role.Button, onClickLabel = stringResource(R.string.read_book),
                onLongClickLabel = stringResource(R.string.manage_book), onLongClick = onLongClick, onClick = onClick)
    ) {
        Box(
            Modifier.fillMaxWidth().height(coverHeight).testTag("shelf-book-cover").clip(shape)
                .background(coverColors[Math.floorMod(book.uri.hashCode(), coverColors.size)])
        ) {
            val image = cover
            if (image != null) Image(image.asImageBitmap(), contentDescription = null,
                modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxWidth().weight(1f).padding(10.dp)) {
                    if (image == null) Text(book.title, color = Color.White, maxLines = 4,
                        overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                }
                val footer = if (image != null) Modifier.drawWithCache {
                    val fade = (12.dp.toPx() / size.height.coerceAtLeast(1f)).coerceAtMost(1f)
                    val shade = Brush.verticalGradient(0f to Color.Transparent,
                        fade to Color.Black.copy(alpha = 0.56f), 1f to Color.Black.copy(alpha = 0.66f))
                    onDrawBehind { drawRect(shade) }
                }.padding(top = 12.dp) else Modifier
                Column(footer.fillMaxWidth().padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    entry.problem?.let {
                        Text(it, Modifier.background(MaterialTheme.colorScheme.errorContainer, RoundedCornerShape(4.dp))
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                            color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.labelSmall,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (book.author.isNotBlank()) Text(book.author, color = Color.White.copy(alpha = 0.96f),
                        style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(book.format, Modifier.weight(1f), color = Color.White, style = MaterialTheme.typography.labelSmall,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(stringResource(R.string.percent, book.progress), color = Color.White,
                            style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        Spacer(Modifier.height(2.dp))
        Text(book.title, Modifier.fillMaxWidth().testTag("shelf-book-title")
            .background(titleBackground, RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp)
            .height(titleHeight),
            color = colors.onSurface, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun BookActions(entry: ShelfEntry, model: ShelfModel, onRead: () -> Unit, onClose: () -> Unit) {
    val book = entry.book
    var action by rememberSaveable { mutableStateOf("") }
    var title by rememberSaveable { mutableStateOf(book.title) }
    var deleteSource by remember { mutableStateOf(false) }
    fun dismiss() {
        if (action.isEmpty()) onClose() else action = ""
    }
    AlertDialog(
        onDismissRequest = ::dismiss,
        title = { Text(when (action) { "remove" -> stringResource(R.string.remove_confirm); "rename" -> stringResource(R.string.rename); else -> book.title }) },
        text = {
            when (action) {
                "remove" -> {
                    Column {
                        Text(stringResource(R.string.removal_prompt, book.title))
                        if (book.fileUri != null) Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .toggleable(deleteSource, role = Role.Checkbox, onValueChange = { deleteSource = it }),
                            verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = deleteSource, onCheckedChange = null)
                            Text(stringResource(R.string.delete_source), Modifier.padding(start = 8.dp))
                        }
                        if (deleteSource) Text(stringResource(R.string.permanent_warning), color = MaterialTheme.colorScheme.error)
                    }
                }
                "rename" -> OutlinedTextField(title, { title = it }, singleLine = true, label = { Text(stringResource(R.string.shelf_title)) })
                else -> Column {
                    Button(onClick = {
                        onRead()
                        onClose()
                    }) { Text(stringResource(R.string.read_book)) }
                    entry.problem?.let {
                        Text(it, color = MaterialTheme.colorScheme.error)
                    }
                    TextButton(onClick = { title = book.title; action = "rename" }) { Text(stringResource(R.string.rename)) }
                    TextButton(onClick = { deleteSource = false; action = "remove" }) { Text(stringResource(R.string.remove_from_shelf)) }
                }
            }
        },
        confirmButton = {
            if (action.isNotEmpty()) TextButton(
                enabled = action != "rename" || title.isNotBlank(),
                onClick = {
                    if (action == "remove") model.remove(book, deleteSource) else model.rename(book, title)
                    onClose()
                }
            ) { Text(when (action) {
                "remove" -> if (deleteSource) stringResource(R.string.delete_forever) else stringResource(R.string.remove)
                else -> stringResource(R.string.save)
            }) }
        },
        dismissButton = { TextButton(onClick = ::dismiss) { Text(if (action.isEmpty()) stringResource(R.string.close) else stringResource(R.string.cancel)) } }
    )
}

