package com.zkryn.reader.ui.reader

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.zkryn.reader.data.ShelfDatabase
import com.zkryn.reader.data.Bookmark
import com.zkryn.reader.reader.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import java.io.File
import java.io.IOException

class ReaderModel(private val app: Application) : AndroidViewModel(app) {
    internal var preferences by mutableStateOf(ReadingPreferences())
        private set
    internal var preferencesLoaded by mutableStateOf(false)
        private set

    private var pendingStore: ReadingPreferences? = null
    private var reflowRequest: Job? = null
    internal var settingsLayoutRevision by mutableIntStateOf(0)
        private set
    private var pendingPreview: ReadingPreferences? = null
    private var previewJob: Job? = null
    private var sourceEdit: Job? = null
    private var pendingRule: String? = null
    private var settingsAnchor: Long? = null
    internal var previewAnchor by mutableStateOf<Long?>(null)
        private set

    init {
        viewModelScope.launch {
            try {
                app.readingPreferences().collect { saved ->
                    if (pendingStore == saved) pendingStore = null
                    if (pendingStore == null) preferences = saved
                    preferencesLoaded = true
                }
            } catch (failure: IOException) {
                error = "无法读取阅读偏好"
                preferencesLoaded = true
            }
        }
    }

    internal fun beginSettings() {
        settingsAnchor = scrollOffset ?: page?.start
    }

    internal fun endSettings() {
        flushPreferencePreview()
        settingsAnchor = null
    }

    internal fun updatePreferences(value: ReadingPreferences, throttled: Boolean = false) {
        pendingPreview = value
        if (!throttled) {
            flushPreferencePreview()
        } else if (previewJob?.isActive != true) {
            previewJob = viewModelScope.launch {
                while (pendingPreview != null) {
                    applyPendingPreferences()
                    delay(90)
                }
            }
        }
    }

    internal fun flushPreferencePreview() {
        previewJob?.cancel()
        previewJob = null
        applyPendingPreferences()
    }

    private fun applyPendingPreferences() {
        val value = pendingPreview ?: return
        pendingPreview = null
        if (value == preferences) return
        val old = preferences
        val position = settingsAnchor ?: scrollOffset ?: page?.start
        val pagedLayoutChanged = !value.continuous && old.copy(
            zones = value.zones, backgroundRgb = value.backgroundRgb,
            textRgb = value.textRgb, volumePages = value.volumePages, keepScreenOn = value.keepScreenOn
        ) != value
        pendingStore = value
        previewAnchor = position
        preferences = value
        savePreferences(app, value) {
            if (pendingStore == value) pendingStore = null
            error = "无法保存阅读偏好"
        }
        if (old.continuous != value.continuous || pagedLayoutChanged) {
            settingsLayoutRevision++
            reflowRequest?.cancel()
            if (position == null) return
            reflowRequest = viewModelScope.launch {
                snapshotFlow { busy }.first { !it }
                if (page?.start != position) turn(position)
            }
        }
    }

    internal fun changeEncoding(encoding: String) {
        sourceEdit?.cancel()
        sourceEdit = viewModelScope.launch {
            snapshotFlow { busy }.first { !it }
            if (encoding != choice) {
                saveScroll()
                rebuild(encoding, rule)
            }
        }
    }

    internal fun previewRuleChange(pattern: String?) {
        pendingRule = pattern
        sourceEdit?.cancel()
        if (pattern == null) return
        sourceEdit = viewModelScope.launch {
            delay(500)
            persistPendingRule()
        }
    }

    internal fun flushRuleChange() {
        if (pendingRule == null) return
        sourceEdit?.cancel()
        sourceEdit = viewModelScope.launch { persistPendingRule() }
    }

    private suspend fun persistPendingRule() {
        snapshotFlow { busy }.first { !it }
        val pattern = pendingRule ?: return
        pendingRule = null
        if (pattern != rule) {
            saveScroll()
            rebuild(choice, pattern)
        }
    }

    private val db = ShelfDatabase.open(app)
    private var source = ""
    private var document: ReadableText? = null
    private val lifetime = viewModelScope.coroutineContext[Job]!!
    private var scan: Job? = null
    var indexing by mutableStateOf(false)
        private set
    var title by mutableStateOf("")
        private set
    var choice by mutableStateOf("自动")
        private set
    var rule by mutableStateOf("")
        private set
    var detected by mutableStateOf("")
        private set
    var isEpub by mutableStateOf(false)
        private set
    private var epubSavedProgress = 0
    var chapters by mutableStateOf(emptyList<Chapter>())
        private set
    var page by mutableStateOf<Page?>(null)
        private set
    var documentRevision by mutableIntStateOf(0)
        private set
    var length by mutableLongStateOf(0)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)

    private var openedOnShelf = false

    fun open(uri: String) {
        if (source.isNotEmpty()) return
        source = uri
        rebuild(null, null)
    }

    fun rebuild(newChoice: String?, newRule: String?) = runTask(indicateLoading = true) {
        prefetch?.result?.cancelAndJoin()
        prefetch = null
        savedScroll?.join()
        scrollOffset = null
        scan?.cancelAndJoin()
        indexing = false
        indexError = null
        val book = withContext(Dispatchers.IO) { db.books().find(source) } ?: error("书架记录不存在")
        title = book.title
        isEpub = book.format == "EPUB"
        if (isEpub) epubSavedProgress = book.progress
        val encoding = newChoice ?: book.encoding
        val pattern = newRule ?: book.chapterRule
        var candidate: ReadableText? = null
        try {
            withContext(Dispatchers.IO) {
                val context = currentCoroutineContext()
                if (book.format == "EPUB") {
                    val archive = openEpub(Uri.parse(source)) { context.ensureActive() }
                    try {
                        val cache = epubCache(archive)
                        val epub = EpubText(archive, cache, eager = false) { context.ensureActive() }
                        candidate = epub
                        epub.scanUntil(book.position) { context.ensureActive() }
                    } catch (failure: Throwable) {
                        if (candidate == null) archive.close()
                        throw failure
                    }
                } else {
                    val globalRules = try {
                        app.globalChapterRules()
                    } catch (_: IOException) {
                        emptyList()
                    }
                    candidate = openText(Uri.parse(source), encoding, pattern, book.position, globalRules) { context.ensureActive() }
                }
            }
            val doc = checkNotNull(candidate)
            val first = withContext(Dispatchers.IO) {
                val result = doc.readerPage(book.position)
                val percent = if (doc is EpubText && !doc.complete) book.progress else doc.percent(result)
                if (result.start != book.position || percent != book.progress ||
                    encoding != book.encoding || pattern != book.chapterRule) {
                    db.books().saveReading(source, result.start, percent, encoding, pattern)
                }
                if (!openedOnShelf && result.text.isNotBlank()) db.books().markOpened(source)
                result
            }
            if (first.text.isNotBlank()) openedOnShelf = true
            val old = document
            document = doc
            documentRevision++
            candidate = null
            old?.close()
            detected = doc.encoding
            length = doc.length
            chapters = doc.chapters
            choice = encoding
            rule = pattern
            page = first
            if (doc is IndexedText && !doc.complete) finishIndex(doc)
            if (doc is EpubText) finishEpub(doc)
        } finally {
            candidate?.close()
        }
    }

    private fun openEpub(uri: Uri, checkpoint: () -> Unit): EpubArchive {
        val resolver = app.contentResolver
        val direct = resolver.openFileDescriptor(uri, "r")?.use { descriptor ->
            val stat = android.system.Os.fstat(descriptor.fileDescriptor)
            if (!android.system.OsConstants.S_ISREG(stat.st_mode)) return@use null
            val path = File("/proc/self/fd/${descriptor.fd}")
            val attributes = runCatching { java.nio.file.Files.readAttributes(path.toPath(), "unix:ctime,lastModifiedTime") }
                .getOrNull()
            if (attributes?.get("ctime") == null || attributes["lastModifiedTime"] == null) return@use null
            val identity = listOf(uri, stat.st_dev, stat.st_ino, stat.st_size,
                attributes["ctime"], attributes["lastModifiedTime"]).joinToString("\u0000")
            // Android 若无法通过描述符路径建立随机访问，回退为有界复制。
            try { EpubArchive.openLocal(path, stat.st_size, identity) }
            catch (_: java.io.FileNotFoundException) { null }
        }
        if (direct != null) return direct
        val stream = resolver.openInputStream(uri) ?: throw IOException("无法打开 EPUB")
        return stream.use { EpubArchive.open(it, app.cacheDir, checkpoint) }
    }

    private fun epubCache(archive: EpubArchive): File? {
        val dir = File(app.cacheDir, "epub-index")
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) return null
        val key = java.security.MessageDigest.getInstance("SHA-256")
            .digest((archive.sourceKey + "\u0000" + archive.contentKey).encodeToByteArray())
            .joinToString("") { "%02x".format(it) }
        return File(dir, "$key.idx")
    }

    private fun finishEpub(doc: EpubText) {
        indexing = !doc.complete
        if (doc.hasCompleteCache) return
        scan = viewModelScope.launch {
            try {
                if (!doc.complete) delay(80)
                withContext(Dispatchers.IO) {
                    val context = currentCoroutineContext()
                    var lastUpdate = android.os.SystemClock.uptimeMillis()
                    var lastSave = lastUpdate
                    while (!doc.complete) {
                        doc.scanNext { context.ensureActive() }
                        val now = android.os.SystemClock.uptimeMillis()
                        if (now - lastUpdate >= 120 || doc.complete) {
                            withContext(Dispatchers.Main) {
                                if (document === doc) {
                                    length = doc.length
                                    chapters = doc.chapters
                                }
                            }
                            lastUpdate = now
                        }
                        if (!doc.complete && now - lastSave >= 1_500) {
                            saveEpubIndex(doc)
                            lastSave = now
                        }
                        delay(1)
                    }
                    saveEpubIndex(doc)
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: Exception) {
                indexError = "目录扫描失败：" + failure.localizedMessage
            } finally {
                if (document === doc) {
                    length = doc.length
                    chapters = doc.chapters
                    indexing = false
                    if (doc.complete && !busy) saveScroll()
                }
            }
        }
    }

    private fun saveEpubIndex(doc: EpubText) {
        try {
            synchronized(epubCacheLock) {
                doc.persist()
                var bytes = 0L
                File(app.cacheDir, "epub-index").listFiles()?.filter { it.extension == "idx" }
                    ?.sortedByDescending(File::lastModified)?.forEachIndexed { index, file ->
                        bytes += file.length()
                        if (index >= 8 || bytes > 96L * 1024 * 1024) file.delete()
                    }
            }
        } catch (failure: IOException) {
            android.util.Log.w("EpubIndex", "无法保存 EPUB 正文缓存", failure)
        }
    }

    private suspend fun ReadableText.readerPage(offset: Long, backwards: Boolean = false, limit: Int = TxtDocument.PAGE_SIZE): Page {
        val page = chapterPage(offset, backwards, limit)
        return if (this is EpubText) prepareImageWindow(page, backwards, limit) else page
    }

    private suspend fun EpubText.prepareImageWindow(page: Page, backwards: Boolean, limit: Int): Page {
        val context = currentCoroutineContext()
        return prepareImages(page, backwards, maxOf(4, limit / 256)) { context.ensureActive() }
    }

    private fun openText(uri: Uri, encoding: String, rule: String, offset: Long, globalRules: List<String>, checkpoint: () -> Unit): ReadableText {
        val resolver = app.contentResolver
        val fd = resolver.openFileDescriptor(uri, "r") ?: throw IOException("无法打开文件")
        val stream = android.os.ParcelFileDescriptor.AutoCloseInputStream(fd)
        try {
            val stat = android.system.Os.fstat(fd.fileDescriptor)
            if (android.system.OsConstants.S_ISREG(stat.st_mode) && stat.st_size > 0) {
                val dir = cacheDirectory(app)
                val modified = runCatching {
                    java.nio.file.Files.getLastModifiedTime(File("/proc/self/fd/" + fd.fd).toPath()).toString()
                }.getOrNull()
                val key = listOf("v4", uri, stat.st_dev, stat.st_ino, stat.st_size, modified, stat.st_mtime,
                    stat.st_ctime, encoding, rule, globalRules.joinToString("\u001f")).joinToString("\u0000")
                val hash = java.security.MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
                val file = if (stat.st_mtime > 0) File(dir, android.util.Base64.encodeToString(hash,
                    android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP) + ".idx") else null
                val doc = IndexedText(stream, encoding, rule, file, globalRules)
                if (!doc.restore()) {
                    doc.scanUntil(offset.coerceAtMost(Long.MAX_VALUE - 720) + 720, checkpoint)
                    if (doc.complete) saveIndex(doc)
                }
                return doc
            }
            return stream.use { TxtDocument.build(it, cacheDirectory(app), encoding, rule, globalRules, checkpoint) }
        } catch (failure: Throwable) {
            stream.close()
            throw failure
        }
    }

    suspend fun previewChapters(pattern: String): List<Chapter> = withContext(Dispatchers.IO) {
        val context = currentCoroutineContext()
        val rules = app.globalChapterRules()
        openText(Uri.parse(source), choice, pattern, 0, rules) { context.ensureActive() }.use { doc ->
            if (doc is IndexedText && !doc.complete) doc.scanUntil(Long.MAX_VALUE) { context.ensureActive() }
            doc.chapters.take(30)
        }
    }

    fun addGlobalChapterRule(pattern: String) {
        pendingRule = null
        sourceEdit?.cancel()
        sourceEdit = viewModelScope.launch {
            try {
                app.storeChapterRule(pattern)
                snapshotFlow { busy }.first { !it }
                saveScroll()
                rebuild(choice, "")
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                error = failure.localizedMessage ?: "无法保存章节规则"
            }
        }
    }

    private fun saveIndex(doc: IndexedText) {
        try {
            doc.persist()
        } catch (failure: IOException) {
            android.util.Log.w("TxtIndex", "无法保存目录，下次打开时重新扫描", failure)
        }
    }

    private fun finishIndex(doc: IndexedText) {
        indexing = true
        scan = viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val context = currentCoroutineContext()
                    var batch = 65536L
                    while (!doc.complete) {
                        doc.scanUntil(doc.length + batch) { context.ensureActive() }
                        withContext(Dispatchers.Main) {
                            length = doc.length
                            chapters = doc.chapters
                        }
                        batch = (batch * 2).coerceAtMost(1048576L)
                    }
                    context.ensureActive()
                    saveIndex(doc)
                }
                chapters = doc.chapters
                length = doc.length
                detected = doc.encoding
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: Exception) {
                indexError = "目录扫描失败：" + failure.localizedMessage
            } finally {
                indexing = false
            }
        }
    }

    var foregroundLoading by mutableStateOf(false)
        private set
    var indexError by mutableStateOf<String?>(null)
        private set

    private data class Prefetch(val offset: Long, val chapters: List<Chapter>, val result: Deferred<Page?>)
    private var prefetch: Prefetch? = null
    private val paginationSize = 1024

    fun prefetchNext(offset: Long) {
        val doc = document ?: return
        if (busy || preferences.continuous || offset >= length || indexing && length - offset < paginationSize) return
        if (prefetch?.offset == offset && prefetch?.chapters === doc.chapters) return
        prefetch?.result?.cancel()
        prefetch = Prefetch(offset, doc.chapters, viewModelScope.async(Dispatchers.IO) {
            try {
                doc.readerPage(offset, limit = paginationSize)
            } catch (_: IOException) {
                null
            }
        })
    }

    private var savedScroll: Job? = null
    var scrollOffset by mutableStateOf<Long?>(null)
        private set

    suspend fun adjacent(offset: Long, backwards: Boolean): Page = withContext(Dispatchers.IO) {
        val doc = checkNotNull(document)
        val page = doc.page(offset, backwards)
        if (doc is EpubText) doc.prepareImageWindow(page, backwards, TxtDocument.PAGE_SIZE) else page
    }

    suspend fun paginationWindow(offset: Long, backwards: Boolean, limit: Int): Page =
        withContext(Dispatchers.IO) { checkNotNull(document).readerPage(offset, backwards, limit) }

    fun readingPercent(start: Long, end: Long = start): Int =
        document?.percent(Page("", start, end)) ?: 0

    internal fun epubDecorations(start: Long, images: Map<Long, android.graphics.Bitmap>): ((Int) -> EpubDecoration?)? {
        val epub = document as? EpubText ?: return null
        return { offset -> epub.decoration(start + offset, images) }
    }

    suspend fun chapterPageStarts(start: Long, end: Long, visible: Page, fit: (Page, Boolean) -> Page): List<Long> =
        withContext(Dispatchers.IO) {
            val doc = checkNotNull(document)
            val starts = ArrayDeque<Long>()
            starts.add(visible.start)
            suspend fun neighbour(position: Long, backwards: Boolean): Long {
                var limit = paginationSize
                while (true) {
                    ensureActive()
                    val window = doc.readerPage(position, backwards, limit)
                    val page = fit(window, backwards)
                    val next = if (backwards) page.start else page.end
                    check(if (backwards) next < position else next > position) { "章节分页未向前推进" }
                    if (backwards && (next > window.start || next <= start) ||
                        !backwards && (next < window.end || next >= end)) return next
                    limit = Math.multiplyExact(limit, 2)
                }
            }
            var at = visible.start
            while (at > start) {
                at = neighbour(at, true)
                starts.addFirst(at)
                yield()
            }
            at = visible.end
            while (at < end) {
                starts.addLast(at)
                at = neighbour(at, false)
                yield()
            }
            starts.toList()
        }

    internal val bookmarks by lazy {
        db.bookmarks().list(source).stateIn(viewModelScope, SharingStarted.Lazily, emptyList())
    }

    fun addBookmark() {
        val doc = document ?: return
        val position = scrollOffset ?: page?.start ?: return
        val uri = source
        viewModelScope.launch {
            try {
                val excerpt = withContext(Dispatchers.IO) {
                    doc.page(position, limit = 60).text.trim().replace('\n', ' ')
                }
                db.bookmarks().add(Bookmark(uri, position, excerpt))
            } catch (failure: IOException) {
                error = "无法添加书签：" + failure.localizedMessage
            }
        }
    }

    fun removeBookmark(bookmark: Bookmark) {
        viewModelScope.launch { db.bookmarks().remove(bookmark) }
    }

    suspend fun searchBody(query: String, start: Long): SearchBatch = withContext(Dispatchers.IO) {
        check(!indexing) { "目录正在建立" }
        val context = currentCoroutineContext()
        checkNotNull(document).search(query, start) { context.ensureActive() }
    }

    fun track(offset: Long) { if (!busy) scrollOffset = offset }

    fun saveScroll(renderedEnd: Long? = null) {
        val at = scrollOffset ?: return
        val doc = document ?: return
        val visible = page?.takeIf { !preferences.continuous && it.start == at }
        val percent = if (doc is EpubText && !doc.complete) epubSavedProgress else
            doc.percent(if (renderedEnd != null) Page("", at, renderedEnd) else visible ?: Page("", at, at))
        val previous = savedScroll
        val encoding = choice
        val pattern = rule
        savedScroll = viewModelScope.launch {
            previous?.join()
            withContext(Dispatchers.IO) { db.books().saveReading(source, at, percent, encoding, pattern) }
        }
    }

    fun turn(offset: Long, backwards: Boolean = false, indicateLoading: Boolean = false) = runTask(indicateLoading) {
        val doc = checkNotNull(document)
        val pending = prefetch
        prefetch = null
        val next = if (!backwards && !preferences.continuous && pending?.offset == offset &&
            pending.chapters === doc.chapters) try {
            pending.result.await()
        } catch (cancel: CancellationException) {
            currentCoroutineContext().ensureActive()
            null
        } else {
            pending?.result?.cancel()
            null
        }
        val result = next ?: withContext(Dispatchers.IO) {
            doc.readerPage(offset, backwards, if (preferences.continuous) TxtDocument.PAGE_SIZE else paginationSize)
        }
        page = result
        scrollOffset = result.start
        saveScroll(result.end)
    }

    private fun runTask(indicateLoading: Boolean, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        foregroundLoading = indicateLoading
        error = null
        viewModelScope.launch {
            try {
                action()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: Exception) {
                error = failure.localizedMessage ?: "读取失败，请检查文件及授权"
            } finally {
                foregroundLoading = false
                busy = false
            }
        }
    }

    override fun onCleared() {
        lifetime.invokeOnCompletion { document?.close(); db.close() }
    }

    companion object {
        private val epubCacheLock = Any()
        // 写入队列独立于阅读页面，返回书架时仍会保存最后一笔设置。
        private val preferenceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        private var preferenceWrite: Job? = null

        private fun savePreferences(app: Application, value: ReadingPreferences, onError: () -> Unit) {
            val previous = preferenceWrite
            preferenceWrite = preferenceScope.launch {
                previous?.join()
                try {
                    app.saveReadingPreferences(value)
                } catch (_: IOException) {
                    onError()
                }
            }
        }

        private var directory: File? = null
        @Synchronized private fun cacheDirectory(app: Application): File {
            directory?.let { return it }
            val dir = File(app.cacheDir, "txt-reader")
            if (!dir.isDirectory && !dir.mkdirs()) throw IOException("无法创建阅读缓存")
            dir.listFiles()?.filter { it.name.endsWith(".txtcache") }?.forEach { it.delete() }
            dir.listFiles()?.filter { it.name.endsWith(".idx") }?.sortedByDescending { it.lastModified() }
                ?.drop(64)?.forEach { it.delete() }
            dir.listFiles()?.filter { it.name.endsWith(".part") }?.forEach { it.delete() }
            directory = dir
            return dir
        }
    }
}
