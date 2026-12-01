/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.ui.bookshelf

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.*
import androidx.datastore.preferences.core.booleanPreferencesKey
import com.zkryn.reader.backup.coordinatedEdit
import com.zkryn.reader.backup.RestoreAccess
import com.zkryn.reader.backup.shelfWriteLock
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.zkryn.reader.R
import com.zkryn.reader.UserMessage
import com.zkryn.reader.data.*
import com.zkryn.reader.failureText
import com.zkryn.reader.ui.theme.ThemeMode
import com.zkryn.reader.ui.theme.saveThemeMode
import java.io.File
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal enum class ShelfSort(val label: Int) {
    RECENT(R.string.sort_recent), TITLE(R.string.sort_title), PROGRESS(R.string.sort_progress)
}

internal val Context.shelfStore by preferencesDataStore("shelf")
private val sortKey = stringPreferencesKey("sort")
private val resumeOnStartupKey = booleanPreferencesKey("resume_on_startup")
private val backgroundFileKey = stringPreferencesKey("background_file")
private val backgroundMaskKey = intPreferencesKey("background_mask")
internal const val DEFAULT_BACKGROUND_MASK = 100
private val bookDirectoryKey = stringPreferencesKey("book_directory")

internal suspend fun Context.savedBookDirectory(): DirectoryLocation? =
    decodeDirectoryLocation(shelfStore.data.first()[bookDirectoryKey])
internal val backgroundLock = Mutex()
private val Context.backgroundDirectory get() = File(filesDir, "shelf-background")

class ShelfModel(app: Application) : AndroidViewModel(app) {
    private val repository = ShelfRepository(app)
    private val readerCache = ReaderCache.from(app)
    private val lock = Mutex()
    private val directoryLock = Mutex()
    internal var cacheBytes by mutableStateOf<Long?>(null)
        private set
    internal var clearingCache by mutableStateOf(false)
        private set

    internal suspend fun loadCacheSize() {
        cacheBytes = withContext(Dispatchers.IO) { readerCache.size() }
    }

    internal fun clearReaderCache() {
        if (clearingCache) return
        clearingCache = true
        viewModelScope.launch {
            try {
                cacheBytes = withContext(Dispatchers.IO) { readerCache.clearUnused() }
            } finally {
                clearingCache = false
            }
        }
    }
    var entries by mutableStateOf(emptyList<ShelfEntry>())
        private set
    var busy by mutableStateOf(true)
        private set
    var message by mutableStateOf<String?>(null)
    internal var sourceToAuthorize by mutableStateOf<Book?>(null)
        private set
    internal var sort by mutableStateOf(ShelfSort.RECENT)
        private set
    internal var resumeOnStartup by mutableStateOf(false)
        private set
    internal var backgroundFile by mutableStateOf<String?>(null)
        private set
    internal var backgroundMask by mutableIntStateOf(DEFAULT_BACKGROUND_MASK)
        private set
    internal var changingBackground by mutableStateOf(false)
        private set
    internal var appearanceError by mutableStateOf<String?>(null)
        private set
    private var backgroundCache: Pair<String, Bitmap>? = null
    internal var directoryLocation by mutableStateOf<DirectoryLocation?>(null)
        private set
    internal var bookDirectory by mutableStateOf<BookDirectory?>(null)
        private set
    internal var directoryBusy by mutableStateOf(false)
        private set
    internal var directoryError by mutableStateOf<String?>(null)
        private set

    init {
        viewModelScope.launch {
            try {
                RestoreAccess.visible(app.shelfStore.data).collect { data ->
                    sort = ShelfSort.entries.firstOrNull { it.name == data[sortKey] } ?: ShelfSort.RECENT
                    resumeOnStartup = data[resumeOnStartupKey] ?: false
                    backgroundFile = data[backgroundFileKey]
                    backgroundMask = data[backgroundMaskKey]?.coerceIn(0, 100) ?: DEFAULT_BACKGROUND_MASK
                }
            } catch (_: java.io.IOException) {
                message = getApplication<Application>().getString(R.string.load_app_settings_failed)
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            backgroundLock.withLock {
                try {
                    if (!RestoreAccess.needsRecovery) cleanBackgrounds(app, app.shelfStore.data.first()[backgroundFileKey])
                } catch (_: IOException) {
                    // 保留现有资源，等下一次成功读取设置后清理。
                }
            }
        }
    }

    internal fun chooseTheme(mode: ThemeMode) {
        viewModelScope.launch {
            try {
                getApplication<Application>().saveThemeMode(mode)
            } catch (_: IOException) {
                appearanceError = getApplication<Application>().getString(R.string.save_theme_failed)
            }
        }
    }

    internal fun loadBookDirectory() = updateDirectory { app ->
        app.savedBookDirectory()
    }

    internal fun authorizeBookDirectory(tree: Uri, modes: Int) = updateDirectory { app ->
        if (!isBookTree(tree) || modes and safRead == 0) throw UserMessage(R.string.provider_no_folder_read)
        val resolver = app.contentResolver
        try {
            resolver.takePersistableUriPermission(tree, modes)
        } catch (error: SecurityException) {
            if (modes and safWrite == 0) throw error
            resolver.takePersistableUriPermission(tree, safRead)
        }
        val location = DirectoryLocation(tree)
        val document = android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, location.documentId)
        if (resolver.getType(document) != android.provider.DocumentsContract.Document.MIME_TYPE_DIR) {
            throw UserMessage(R.string.not_readable_folder)
        }
        app.shelfStore.coordinatedEdit { it[bookDirectoryKey] = location.encode() }
        location
    }

    internal fun openDirectory(entry: BookDirectoryEntry) {
        val location = directoryLocation ?: return
        if (!entry.folder || bookDirectory?.entries?.contains(entry) != true ||
            entry.id == location.documentId || entry.id in location.path) return
        navigateDirectory(location.copy(path = location.path + entry.id))
    }

    internal fun parentDirectory() {
        val location = directoryLocation ?: return
        if (location.path.isNotEmpty()) navigateDirectory(location.copy(path = location.path.dropLast(1)))
    }

    private fun navigateDirectory(location: DirectoryLocation) = updateDirectory { app ->
        app.shelfStore.coordinatedEdit { it[bookDirectoryKey] = location.encode() }
        location
    }

    private fun updateDirectory(location: suspend (Application) -> DirectoryLocation?) {
        viewModelScope.launch {
            directoryLock.withLock {
                directoryBusy = true
                directoryError = null
                bookDirectory = null
                val app = getApplication<Application>()
                try {
                    val next = withContext(Dispatchers.IO) { location(app) }
                    directoryLocation = next
                    bookDirectory = next?.let { withContext(Dispatchers.IO) { app.queryBookDirectory(it) } }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    directoryError = if (error is SecurityException) getApplication<Application>().getString(R.string.folder_reauthorize)
                        else getApplication<Application>().failureText(error, R.string.read_folder_failed)
                } finally {
                    directoryBusy = false
                }
            }
        }
    }

    internal fun setBackgroundMask(percent: Int) {
        viewModelScope.launch {
            try {
                getApplication<Application>().shelfStore.coordinatedEdit { it[backgroundMaskKey] = percent.coerceIn(0, 100) }
            } catch (_: IOException) {
                appearanceError = getApplication<Application>().getString(R.string.save_mask_failed)
            }
        }
    }

    internal suspend fun loadBackground(name: String): Bitmap? = withContext(Dispatchers.IO) {
        backgroundLock.withLock {
            val app = getApplication<Application>()
            try {
                if (app.shelfStore.data.first()[backgroundFileKey] != name) return@withLock null
                backgroundCache?.takeIf { it.first == name }?.let { return@withLock it.second }
                decodeShelfBackground(File(app.backgroundDirectory, name)).also { backgroundCache = name to it }
            } catch (_: IOException) {
                null
            }
        }
    }

    internal fun changeBackground(uri: Uri?) {
        if (changingBackground) return
        changingBackground = true
        appearanceError = null
        viewModelScope.launch {
            val app = getApplication<Application>()
            try {
                withContext(Dispatchers.IO) {
                    backgroundLock.withLock {
                        val asset = uri?.let { copyBackground(app, it) }
                        withContext(NonCancellable) {
                            try {
                                app.shelfStore.coordinatedEdit { data ->
                                    if (asset == null) data.remove(backgroundFileKey) else data[backgroundFileKey] = asset.first
                                }
                            } catch (failure: IOException) {
                                asset?.let { File(app.backgroundDirectory, it.first).delete() }
                                throw failure
                            }
                            backgroundCache = asset
                            cleanBackgrounds(app, asset?.first)
                        }
                    }
                }
            } catch (failure: IOException) {
                appearanceError = getApplication<Application>().getString(R.string.update_background_detail, getApplication<Application>().failureText(failure, R.string.read_image_failed))
            } finally {
                changingBackground = false
            }
        }
    }

    private suspend fun copyBackground(app: Application, uri: Uri): Pair<String, Bitmap> {
        val folder = app.backgroundDirectory
        if (!folder.isDirectory && !folder.mkdirs()) throw UserMessage(R.string.background_storage_failed)
        val file = File.createTempFile("image-", ".asset", folder)
        try {
            val input = app.contentResolver.openInputStream(uri) ?: throw UserMessage(R.string.open_image_failed)
            input.use { source ->
                file.outputStream().use { destination ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = source.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > MAX_BACKGROUND_BYTES) throw UserMessage(R.string.image_size_limit)
                        destination.write(buffer, 0, read)
                    }
                }
            }
            return file.name to decodeShelfBackground(file)
        } catch (failure: Exception) {
            file.delete()
            if (failure is SecurityException || failure is IllegalArgumentException)
                throw UserMessage(R.string.read_image_failed, failure)
            throw failure
        }
    }

    private fun cleanBackgrounds(app: Application, keep: String?) {
        app.backgroundDirectory.listFiles()?.forEach { file ->
            if (file.name != keep && file.name.startsWith("image-") && file.name.endsWith(".asset")) file.delete()
        }
    }

    internal fun setResumeOnStartup(enabled: Boolean) {
        viewModelScope.launch {
            try {
                getApplication<Application>().shelfStore.coordinatedEdit { it[resumeOnStartupKey] = enabled }
            } catch (_: java.io.IOException) {
                message = getApplication<Application>().getString(R.string.save_resume_failed)
            }
        }
    }

    internal suspend fun startupBook(): Book? = withContext(Dispatchers.IO) {
        try {
            if (getApplication<Application>().shelfStore.data.first()[resumeOnStartupKey] == true) {
                repository.startupBook()
            } else null
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            null
        }
    }

    internal fun chooseSort(value: ShelfSort) {
        viewModelScope.launch {
            try {
                getApplication<Application>().shelfStore.coordinatedEdit { it[sortKey] = value.name }
            } catch (_: java.io.IOException) {
                message = getApplication<Application>().getString(R.string.save_sort_failed)
            }
        }
    }

    fun refresh() = update { null }
    internal fun clearInvalid(confirmed: Set<String>) = update {
        getApplication<Application>().getString(R.string.backup_invalid_removed, repository.removeInvalid(confirmed))
    }
    fun importFiles(uris: List<Uri>, allowWrite: Boolean) = update { repository.importFiles(uris, allowWrite) }
    internal fun importDirectoryBooks(tree: Uri, uris: List<Uri>) =
        update { repository.importFiles(uris, allowWrite = false, tree = tree) }
    internal suspend fun sourceStatus(bookUri: String): ShelfEntry? = withContext(Dispatchers.IO) {
        repository.sourceStatus(bookUri)
    }

    internal fun relink(bookUri: String, uri: Uri, allowWrite: Boolean) =
        update { repository.relink(bookUri, uri, allowWrite) }
    fun remove(book: Book, deleteSource: Boolean) = update {
        repository.remove(book, deleteSource)
        if (deleteSource) getApplication<Application>().getString(R.string.source_deleted_and_removed) else getApplication<Application>().getString(R.string.book_removed)
    }
    fun rename(book: Book, title: String) = update { repository.rename(book, title); getApplication<Application>().getString(R.string.book_renamed) }

    internal fun dismissSourceAuthorization() {
        sourceToAuthorize = null
    }

    internal fun deleteAuthorizedSource(bookUri: String, uri: Uri, allowWrite: Boolean) = update {
        repository.deleteAuthorizedSource(bookUri, uri, allowWrite)
        getApplication<Application>().getString(R.string.source_deleted_and_removed)
    }

    private fun update(operation: () -> String?) {
        viewModelScope.launch {
            lock.withLock {
                busy = true
                try {
                    val (result, latest) = withContext(Dispatchers.IO) {
                        shelfWriteLock.withLock {
                            RestoreAccess.requireWritable()
                            operation() to repository.list()
                        }
                    }
                    entries = latest
                    if (result != null) message = result
                } catch (error: CancellationException) {
                    throw error
                } catch (error: SourceWriteRequired) {
                    sourceToAuthorize = error.book
                } catch (error: Exception) {
                    message = getApplication<Application>().getString(R.string.shelf_operation_failed, getApplication<Application>().failureText(error, R.string.try_again))
                } finally {
                    busy = false
                }
            }
        }
    }

    override fun onCleared() = repository.close()
}
