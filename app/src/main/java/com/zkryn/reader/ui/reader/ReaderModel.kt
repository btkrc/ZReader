/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.ui.reader

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.zkryn.reader.R
import com.zkryn.reader.UserMessage
import com.zkryn.reader.data.Bookmark
import com.zkryn.reader.data.ReaderCache
import com.zkryn.reader.data.ShelfDatabase
import com.zkryn.reader.data.bookReadUri
import com.zkryn.reader.failureText
import com.zkryn.reader.reader.*
import java.io.File
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn

internal class SearchLanding(val window: Page, val offset: Long)

class ReaderModel(private val app: Application) : AndroidViewModel(app) {
    private val readerCache = ReaderCache.from(app)
    private lateinit var cacheLease: ReaderCache.Lease
    internal var preferences by mutableStateOf(ReadingPreferences())
        private set
    internal var preferencesLoaded by mutableStateOf(false)
        private set

    private var pendingStore: ReadingPreferences? = null
    private var reflowRequest: Job? = null
    internal var pagedReflowAnchor by mutableStateOf<Long?>(null)
    internal var localTxtReflow by mutableStateOf(false)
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
                error = app.getString(R.string.load_reader_prefs_failed)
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
        val pagedLayoutChanged = !value.continuous && old.forLayout() != value.forLayout()
        pendingStore = value
        previewAnchor = position
        preferences = value
        savePreferences(app, value) {
            if (pendingStore == value) pendingStore = null
            error = app.getString(R.string.save_reader_prefs_failed)
        }
        if (old.continuous != value.continuous || pagedLayoutChanged) {
            settingsLayoutRevision++
            localTxtReflow = false
            reflowRequest?.cancel()
            pagedReflowAnchor = position.takeUnless { value.continuous }
            if (!value.continuous || position == null) return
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
        cacheLease = readerCache.acquire(uri)
        rebuild(null, null)
    }

    fun rebuild(newChoice: String?, newRule: String?) = runTask(indicateLoading = true) {
        val search = searchJob
        resetSearchResults()
        search?.join()
        localTxtReflow = false
        prefetch?.result?.cancelAndJoin()
        prefetch = null
        savedScroll?.join()
        scrollOffset = null
        scan?.cancelAndJoin()
        indexing = false
        indexError = null
        val book = withContext(Dispatchers.IO) { db.books().find(source) } ?: throw UserMessage(R.string.shelf_record_missing)
        title = book.title
        isEpub = book.format == "EPUB"
        if (isEpub) epubSavedProgress = book.progress
        val encoding = newChoice ?: book.encoding
        val pattern = newRule ?: book.chapterRule
        var candidate: ReadableText? = null
        try {
            withContext(Dispatchers.IO) {
                val context = currentCoroutineContext()
                val file = app.bookReadUri(book.fileUri)
                if (book.format == "EPUB") {
                    val archive = openEpub(file) { context.ensureActive() }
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
                    candidate = openText(file, encoding, pattern, book.position, globalRules) { context.ensureActive() }
                }
            }
            val doc = checkNotNull(candidate)
            val first = withContext(Dispatchers.IO) {
                val result = doc.readerPage(book.position)
                if (book.uri.startsWith("pending:") && book.position > 0 && book.position >= doc.length) {
                    throw UserMessage(R.string.backup_anchor_invalid)
                }
                val percent = if (doc is EpubText && !doc.complete) book.progress else doc.percent(result)
                if (result.start != book.position || percent != book.progress ||
                    encoding != book.encoding || pattern != book.chapterRule) {
                    db.books().saveReading(source, result.start, percent, encoding, pattern)
                }
                if (!openedOnShelf && result.text.isNotBlank()) {
                    db.books().markOpened(source)
                    cacheLease.markRead()
                    readerCache.scheduleLimit()
                }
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
        val stream = resolver.openInputStream(uri) ?: throw UserMessage(R.string.open_epub_failed)
        return stream.use { EpubArchive.open(it, cacheLease.directory(), checkpoint) }
    }

    private fun epubCache(archive: EpubArchive): File? {
        val dir = try {
            cacheLease.directory()
        } catch (_: UserMessage) {
            return null
        }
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
                if (document === doc) {
                    val message = if (doc.chapters.isEmpty()) R.string.index_failed else R.string.epub_index_partial
                    indexError = app.getString(message, app.failureText(failure, R.string.read_file_failed))
                }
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
            }
            readerCache.scheduleLimit()
        } catch (failure: IOException) {
            android.util.Log.w("EpubIndex", "无法保存 EPUB 正文缓存", failure)
        }
    }

    private suspend fun ReadableText.readerPage(offset: Long, backwards: Boolean = false, limit: Int = TxtDocument.PAGE_SIZE,
        boundaries: List<Chapter> = chapters): Page {
        // 回翻接近章首时一起测量剩余前缀，使最后两页都能使用完整行作为交界。
        val distance = if (backwards && localTxtReflow && this !is EpubText)
            offset - (boundaries.getOrNull(currentChapterIndex(boundaries, offset - 1))?.offset ?: 0L) else 0L
        val size = if (distance in (limit + 1L)..minOf(Int.MAX_VALUE.toLong(), limit * 2L)) distance.toInt() else limit
        val page = chapterPage(offset, backwards, size, boundaries)
        return if (this is EpubText) prepareImageWindow(page, backwards, limit) else page
    }

    private suspend fun EpubText.prepareImageWindow(page: Page, backwards: Boolean, limit: Int): Page {
        val context = currentCoroutineContext()
        return prepareImages(page, backwards, maxOf(4, limit / 256)) { context.ensureActive() }
    }

    private fun openText(uri: Uri, encoding: String, rule: String, offset: Long, globalRules: List<String>, checkpoint: () -> Unit): ReadableText {
        val resolver = app.contentResolver
        val fd = resolver.openFileDescriptor(uri, "r") ?: throw UserMessage(R.string.open_file_failed)
        val stream = android.os.ParcelFileDescriptor.AutoCloseInputStream(fd)
        try {
            val stat = android.system.Os.fstat(fd.fileDescriptor)
            if (android.system.OsConstants.S_ISREG(stat.st_mode) && stat.st_size > 0) {
                val dir = cacheLease.directory()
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
            return stream.use { TxtDocument.build(it, cacheLease.directory(), encoding, rule, globalRules, checkpoint) }
        } catch (failure: Throwable) {
            stream.close()
            throw failure
        }
    }

    suspend fun previewChapters(pattern: String): List<Chapter> = withContext(Dispatchers.IO) {
        val context = currentCoroutineContext()
        val rules = app.globalChapterRules()
        val book = db.books().find(source) ?: throw UserMessage(R.string.book_not_on_shelf)
        openText(app.bookReadUri(book.fileUri), choice, pattern, 0, rules) { context.ensureActive() }.use { doc ->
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
                error = app.failureText(failure, R.string.save_rule_failed)
            }
        }
    }

    private fun saveIndex(doc: IndexedText) {
        try {
            doc.persist()
            readerCache.scheduleLimit()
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
                indexError = app.getString(R.string.index_failed, app.failureText(failure, R.string.read_file_failed))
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

    suspend fun selectionWordContext(offset: Long, size: Int): Page? {
        val doc = document ?: return null
        val start = (offset - WORD_CONTEXT).coerceAtLeast(0L)
        return withContext(Dispatchers.IO) {
            try {
                doc.page(start, limit = (offset - start).toInt() + size + WORD_CONTEXT)
            } catch (_: IOException) {
                null
            }
        }
    }

    suspend fun adjacent(offset: Long, backwards: Boolean): Page = withContext(Dispatchers.IO) {
        val doc = checkNotNull(document)
        val page = doc.page(offset, backwards)
        if (doc is EpubText) doc.prepareImageWindow(page, backwards, TxtDocument.PAGE_SIZE) else page
    }

    suspend fun paginationWindow(offset: Long, backwards: Boolean, limit: Int, boundaries: List<Chapter>? = null): Page =
        withContext(Dispatchers.IO) {
            val doc = checkNotNull(document)
            doc.readerPage(offset, backwards, limit, boundaries ?: doc.chapters)
        }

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
                    check(if (backwards) next < position else next > position) { throw UserMessage(R.string.page_count_no_advance) }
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

    fun addBookmark(onSaved: () -> Unit) {
        val doc = document ?: return
        val position = scrollOffset ?: page?.start ?: return
        val uri = source
        viewModelScope.launch {
            try {
                val excerpt = withContext(Dispatchers.IO) {
                    doc.page(position, limit = 60).text.trim().replace('\n', ' ')
                }
                db.bookmarks().add(Bookmark(uri, position, excerpt))
                onSaved()
            } catch (failure: IOException) {
                error = app.getString(R.string.bookmark_failed, app.failureText(failure, R.string.try_again))
            }
        }
    }

    fun removeBookmark(bookmark: Bookmark) {
        viewModelScope.launch { db.bookmarks().remove(bookmark) }
    }

    var searchDraft by mutableStateOf("")
        private set
    internal var searchResults by mutableStateOf<SearchMatches?>(null)
        private set
    var searching by mutableStateOf(false)
        private set
    var searchError by mutableStateOf<String?>(null)
        private set
    var searchOrigin by mutableStateOf<Long?>(null)
        private set
    var searchIndex by mutableIntStateOf(-1)
        private set
    private var requestedMatch by mutableStateOf<Int?>(null)
    private var searchLanding by mutableStateOf<SearchLanding?>(null)
    internal fun searchLandingFor(window: Page): SearchLanding? = searchLanding?.takeIf { it.window === window }
    val searchNavigationIndex: Int get() = requestedMatch ?: searchIndex
    private var searchJob: Job? = null
    private var searchVersion = 0

    internal val canStartSearch: Boolean
        get() = !indexing && !busy && !searching && searchDraft.isNotBlank() && document != null

    private var searchFromSelection = false

    fun searchSelection(text: String) {
        cancelSearch()
        searchDraft = text
        searchFromSelection = true
        startSearch()
    }

    internal suspend fun prepareSearch() {
        if (searchFromSelection) {
            searchFromSelection = false
            return
        }
        if (searchOrigin != null) searchResults?.let {
            searchDraft = it.query
            return
        }
        val version = searchVersion
        try {
            lastSearchWrite?.join()
            val query = app.lastBodySearch().orEmpty()
            if (searchVersion == version) searchDraft = query
        } catch (_: IOException) {
            if (searchVersion == version) searchError = app.getString(R.string.load_search_term_failed)
        }
    }

    fun editSearch(query: String) {
        searchDraft = query.take(128)
        cancelSearch()
        searchError = null
    }

    private fun resetSearchResults() {
        cancelSearch()
        searchResults = null
        searchIndex = -1
        searchError = null
    }

    fun cancelSearch() {
        searchVersion++
        searchJob?.cancel()
        searchJob = null
        searching = false
    }

    fun startSearch() {
        if (!canStartSearch) return
        val book = document ?: return
        val query = if (searchFromSelection) searchDraft else searchDraft.trim()
        resetSearchResults()
        searchDraft = query
        val version = searchVersion
        searching = true
        val previousWrite = lastSearchWrite
        lastSearchWrite = preferenceScope.launch {
            previousWrite?.join()
            try {
                app.saveLastBodySearch(query)
            } catch (_: IOException) {
                if (searchVersion == version) searchError = app.getString(R.string.save_search_term_failed)
            }
        }
        searchJob = viewModelScope.launch {
            try {
                val matches = withContext(Dispatchers.IO) {
                    val context = currentCoroutineContext()
                    book.search(query) { context.ensureActive() }
                }
                if (searchVersion == version && document === book) searchResults = matches
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: Exception) {
                if (searchVersion == version) searchError = app.failureText(failure, R.string.search_failed)
            } finally {
                if (searchVersion == version) searching = false
            }
        }
    }

    internal suspend fun searchExcerpt(matches: SearchMatches, index: Int): SearchExcerpt? = withContext(Dispatchers.IO) {
        if (searchResults !== matches) return@withContext null
        try {
            document?.excerpt(matches[index], matches.query.length)
        } catch (_: IOException) {
            null
        }
    }

    fun jumpToMatch(index: Int) {
        val matches = searchResults ?: return
        if (index !in 0 until matches.size || busy && requestedMatch == null) return
        if (searchOrigin == null) {
            val origin = scrollOffset ?: page?.start ?: return
            saveScroll()
            searchOrigin = origin
        }
        requestedMatch = index
        if (busy) return
        runTask(indicateLoading = true) {
            try {
                while (searchResults === matches) {
                    val target = requestedMatch ?: break
                    val offset = matches[target]
                    val tail = readTurn(offset)
                    val chapterStart = currentChapter(chapters, offset, length, title).start
                    val result = if (offset > chapterStart && tail.start == offset) {
                        val prefix = paginationWindow(offset, backwards = true, limit = paginationSize * 2)
                        if (prefix.end == tail.start && prefix.start >= chapterStart && prefix.text.isNotEmpty()) {
                            Page(prefix.text + tail.text, prefix.start, tail.end, prefix.paragraphStart, prefix.images + tail.images)
                        } else tail
                    } else tail
                    if (requestedMatch == target && searchResults === matches) {
                        searchIndex = target
                        showPage(result, result)
                        searchLanding = SearchLanding(checkNotNull(page), offset)
                        break
                    }
                }
            } finally {
                requestedMatch = null
            }
        }
    }

    fun finishSearch(restore: Boolean) {
        val origin = searchOrigin ?: return
        if (busy) return
        runTask(indicateLoading = restore) {
            if (restore) {
                val result = readTurn(origin)
                showPage(result, result)
            }
            searchOrigin = null
            resetSearchResults()
            saveScroll()
        }
    }

    fun track(offset: Long) { if (!busy) scrollOffset = offset }

    fun saveScroll(renderedEnd: Long? = null) {
        if (searchOrigin != null) return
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
        val result = readTurn(offset, backwards)
        showPage(result, result)
    }

    private suspend fun readTurn(offset: Long, backwards: Boolean = false): Page {
        val doc = checkNotNull(document)
        pagedReflowAnchor = null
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
        return next ?: withContext(Dispatchers.IO) {
            doc.readerPage(offset, backwards, if (preferences.continuous) TxtDocument.PAGE_SIZE else paginationSize)
        }
    }

    internal fun showPage(window: Page, visible: Page) {
        searchLanding = null
        prefetch?.result?.cancel()
        prefetch = null
        page = window
        scrollOffset = visible.start
        saveScroll(visible.end)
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
                error = app.failureText(failure, R.string.reading_failed)
            } finally {
                foregroundLoading = false
                busy = false
            }
        }
    }

    override fun onCleared() {
        lifetime.invokeOnCompletion {
            try {
                document?.close()
            } finally {
                if (::cacheLease.isInitialized) cacheLease.close()
                db.close()
            }
        }
    }

    companion object {
        private val epubCacheLock = Any()
        // 写入队列独立于阅读页面，返回书架时仍会保存设置和已提交的搜索词。
        private val preferenceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        private var preferenceWrite: Job? = null
        private var lastSearchWrite: Job? = null

        internal suspend fun awaitSavedPreferences() = withContext(Dispatchers.Main.immediate) {
            preferenceWrite?.join()
        }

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

    }
}
