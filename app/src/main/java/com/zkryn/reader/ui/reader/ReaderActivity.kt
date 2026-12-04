/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.ui.reader

import com.zkryn.reader.backup.RestoreAccess
import com.zkryn.reader.backup.deferForRecovery
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.zkryn.reader.R
import com.zkryn.reader.UserMessage
import com.zkryn.reader.failureText
import com.zkryn.reader.reader.Chapter
import com.zkryn.reader.reader.Page
import com.zkryn.reader.reader.headingRanges
import com.zkryn.reader.ui.theme.LocalNightTheme
import com.zkryn.reader.ui.theme.ZReaderTheme
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal val PageRowsKey = SemanticsPropertyKey<List<ChineseLayout.Row>>("ReadingRows")
internal val PageLineGapKey = SemanticsPropertyKey<Float>("ReadingPageExtraGap")
internal val ReadingRangeKey = SemanticsPropertyKey<LongRange>("ReadingSourceRange")
private var SemanticsPropertyReceiver.readingRange by ReadingRangeKey

class ReaderActivity : ComponentActivity() {
    private var readerLease = false
    private val model: ReaderModel by viewModels()
    private var volumeTurn: ((Boolean) -> Unit)? = null
    private var readerInForeground = false

    internal companion object {
        const val AUTO_RESUME_EXTRA = "autoResume"
    }

    override fun onDestroy() {
        super.onDestroy()
        if (readerLease) RestoreAccess.leaveReader()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val turn = volumeTurn
        if (turn != null && (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            if (event.repeatCount == 0) turn(keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (volumeTurn != null && (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)) return true
        return super.onKeyUp(keyCode, event)
    }

    private fun updateScreenAwake(keepScreenOn: Boolean) {
        if (readerInForeground && keepScreenOn) window.addFlags(FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(FLAG_KEEP_SCREEN_ON)
    }

    override fun onResume() {
        super.onResume()
        if (!readerLease) return
        readerInForeground = true
        updateScreenAwake(model.preferencesLoaded && model.preferences.keepScreenOn)
    }

    override fun onPause() {
        readerInForeground = false
        window.clearFlags(FLAG_KEEP_SCREEN_ON)
        if (readerLease) model.saveScroll()
        super.onPause()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent.getStringExtra("bookUri") ?: return finish()
        if (deferForRecovery()) return
        readerLease = RestoreAccess.enterReader()
        if (!readerLease) { finish(); return }
        enableEdgeToEdge(navigationBarStyle = SystemBarStyle.auto(
            android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT))
        model.open(uri)
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        setContent {
            ZReaderTheme {
                val keepScreenOn = model.preferencesLoaded && model.preferences.keepScreenOn
                LaunchedEffect(keepScreenOn) { updateScreenAwake(keepScreenOn) }
                if (intent.getBooleanExtra(AUTO_RESUME_EXTRA, false)) {
                    LaunchedEffect(model.busy, model.page, model.error) {
                        if (!model.busy && (model.page?.text?.isBlank() == true ||
                            model.page == null && model.error != null)) finish()
                    }
                }
                ReaderScreen(model, ::finish, { status, navigation ->
                    bars.isAppearanceLightStatusBars = status.luminance() > .179f
                    bars.isAppearanceLightNavigationBars = navigation.luminance() > .179f
                }) { volumeTurn = it }
            }
        }
    }
}

@Composable
private fun ReaderScreen(
    model: ReaderModel, back: () -> Unit, updateSystemBars: (Color, Color) -> Unit,
    setVolume: (((Boolean) -> Unit)?) -> Unit
) {
    var dialog by rememberSaveable { mutableIntStateOf(0) }
    var menu by rememberSaveable { mutableStateOf(false) }
    val browsing = model.searchOrigin != null
    var confirmSearchExit by rememberSaveable { mutableStateOf(false) }
    fun closeSearchPage() {
        model.cancelSearch()
        dialog = 0
    }
    fun requestSearchExit() {
        if (model.busy) return
        if (model.searchOrigin != null) {
            menu = false
            confirmSearchExit = true
        } else closeSearchPage()
    }
    BackHandler(browsing && !menu && dialog == 0) { requestSearchExit() }
    BackHandler(menu) { menu = false }
    val searchList = key(model.searchResults) { rememberLazyListState() }
    val notice = remember { SnackbarHostState() }
    val noticeScope = rememberCoroutineScope()
    val bookmarkAdded = stringResource(R.string.bookmark_added)
    val prefs = model.preferences
    val continuous = prefs.continuous
    val page = model.page
    var previousEnd by remember(model.settingsLayoutRevision) { mutableLongStateOf(-1L) }
    fun finishSearch(restore: Boolean) {
        confirmSearchExit = false
        closeSearchPage()
        if (restore) previousEnd = -1
        model.finishSearch(restore)
    }
    val palette = MaterialTheme.colorScheme
    val night = LocalNightTheme.current
    val paper = (if (night) prefs.nightBackgroundRgb else prefs.backgroundRgb)?.let { Color(it or (0xff shl 24)) }
        ?: palette.surface
    val ink = (if (night) prefs.nightTextRgb else prefs.textRgb)?.let { Color(it or (0xff shl 24)) }
        ?: palette.onSurface
    val hitColor = searchInk(paper)
    var continuousView by remember { mutableStateOf<ContinuousText?>(null) }
    var pagedTurn by remember { mutableStateOf<((Boolean) -> Unit)?>(null) }
    var pageMotion by remember { mutableStateOf<PageTurnMotion?>(null) }
    var windowWidth by remember { mutableIntStateOf(0) }
    val currentTurn by rememberUpdatedState(pagedTurn)
    fun jumpMatch(index: Int) {
        previousEnd = -1
        model.jumpToMatch(index)
    }
    SideEffect {
        val surfacePage = menu || dialog == R.string.contents || dialog == R.string.settings || dialog == R.string.chapter_rules
        updateSystemBars(if (surfacePage) palette.surface else paper, if (surfacePage) palette.surface else paper)
        if (prefs.volumePages && dialog == 0 && !menu && page != null) setVolume { forward ->
            if (continuous) continuousView?.turnViewport(forward) else currentTurn?.invoke(forward)
        } else setVolume(null)
    }
    DisposableEffect(Unit) { onDispose { setVolume(null) } }
    var showLoading by remember { mutableStateOf(false) }
    LaunchedEffect(model.foregroundLoading) {
        showLoading = false
        if (model.foregroundLoading) {
            delay(350)
            showLoading = true
        }
    }
    Box(Modifier.fillMaxSize().onSizeChanged { windowWidth = it.width }) {
        Scaffold(
            modifier = if (dialog == R.string.contents) Modifier.semantics { hideFromAccessibility() } else Modifier,
            containerColor = paper, contentWindowInsets = WindowInsets.safeDrawing
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding)) {
                Column(Modifier.fillMaxSize()) {
                    if (page == null) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            if (!model.busy) TextButton(onClick = { model.rebuild(null, null) }) { Text(stringResource(R.string.retry_reading)) }
                        }
                    } else {
                        if (continuous) {
                            val landing = model.searchLandingFor(page)
                            key(page, landing) {
                                var selection by remember { mutableStateOf<BodySelection?>(null) }
                                Box(Modifier.weight(1f).fillMaxWidth()) {
                                    androidx.compose.ui.viewinterop.AndroidView(
                                        factory = { ContinuousText(it, model, page, landing?.offset, { selection = it }) { menu = true }
                                            .also { view -> continuousView = view } },
                                        update = {
                                            it.configure(prefs, ink.toArgb(), model.length, model.chapters, model.previewAnchor)
                                            it.setSearchHits(model.searchResults.takeIf { browsing }, hitColor.toArgb())
                                        },
                                        modifier = Modifier.fillMaxSize().testTag("continuous-body")
                                    )
                                    selection?.let { selected ->
                                        SelectionLayer(selected, ink, { selection = null }, {
                                            model.searchSelection(it)
                                            dialog = R.string.search
                                        }, !model.indexing && !model.busy, model::selectionWordContext)
                                    }
                                }
                                ReaderFooter(model, ink, prefs.horizontalMargin, continuous = true)
                            }
                        } else key(model.settingsLayoutRevision) {
                            PagedText(model, page, prefs, previousEnd, { previousEnd = it }, ink,
                                { action -> pagedTurn = action }, { menu = true }, { dialog = it },
                                windowWidth, { pageMotion = it }, hitColor)
                        }
                    }
                }
                model.error?.let { message ->
                    Surface(Modifier.align(Alignment.TopCenter)) {
                        Text(message, Modifier.padding(8.dp), color = palette.error)
                    }
                }
                if (showLoading && model.foregroundLoading) {
                    LinearProgressIndicator(Modifier.align(Alignment.TopCenter).fillMaxWidth().testTag("reader-loading"),
                        color = MaterialTheme.colorScheme.primary)
                }
            }
            pageMotion?.let { motion ->
                motion.Sheets(prefs.pageTurnAnimation, model, prefs, paper, ink, padding)
            }
            if (browsing && !menu && dialog == 0) {
                Box(Modifier.fillMaxSize().padding(padding)) {
                    val index = model.searchNavigationIndex
                    val results = model.searchResults
                    if (model.searchIndex >= 0 && index >= 0 && results != null) {
                        SearchStep(R.string.previous_match, index, results.size, index > 0,
                            Modifier.align(Alignment.CenterStart).offset(y = 48.dp), "previous-search-match") { jumpMatch(index - 1) }
                        SearchStep(R.string.next_match, index, results.size, index + 1 < results.size,
                            Modifier.align(Alignment.CenterEnd).offset(y = 48.dp), "next-search-match") { jumpMatch(index + 1) }
                    }
                    SearchOverlay(Modifier.align(Alignment.BottomCenter).padding(start = 8.dp, end = 8.dp, bottom = 24.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = { dialog = R.string.search }, enabled = !model.busy,
                                contentPadding = menuButtonPadding) { Text(stringResource(R.string.back_to_search)) }
                            TextButton(onClick = { requestSearchExit() }, enabled = !model.busy,
                                contentPadding = menuButtonPadding) { Text(stringResource(R.string.exit_search)) }
                        }
                    }
                }
            }
        }
        if (menu) {
            Box(Modifier.matchParentSize().clickable(onClickLabel = stringResource(R.string.close_read_menu)) { menu = false })
            Surface(Modifier.align(Alignment.TopCenter).fillMaxWidth().testTag("reader-menu-top"), color = palette.surface) {
                Row(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
                    verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = {
                        if (browsing) requestSearchExit() else back()
                    }, enabled = !browsing || !model.busy) { Text(stringResource(R.string.back)) }
                    Text(model.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    TextButton(onClick = { menu = false; dialog = R.string.search },
                        enabled = !model.busy && page != null, contentPadding = menuButtonPadding) {
                        Text(stringResource(R.string.search))
                    }
                    TextButton(onClick = {
                        model.addBookmark {
                            noticeScope.launch {
                                notice.currentSnackbarData?.dismiss()
                                notice.showSnackbar(bookmarkAdded, duration = SnackbarDuration.Short)
                            }
                        }
                    }, enabled = !model.busy && page != null, contentPadding = menuButtonPadding) {
                        Text(stringResource(R.string.add_bookmark), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    }
                }
            }
            Surface(Modifier.align(Alignment.BottomCenter).fillMaxWidth().testTag("reader-menu-bottom"), color = palette.surface) {
                Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))) {
                    ChapterNavigation(model) { offset, backwards ->
                        previousEnd = if (backwards && !continuous) offset else -1
                        model.turn(offset, backwards = backwards, indicateLoading = true)
                    }
                    Row(Modifier.fillMaxWidth()) {
                        DirectoryButton(model, Modifier.weight(1f)) { menu = false; dialog = R.string.contents }
                        for (action in listOf(R.string.layout, R.string.colors, R.string.settings)) {
                            TextButton(onClick = { menu = false; dialog = action }, enabled = !model.busy,
                                modifier = Modifier.weight(1f), contentPadding = menuButtonPadding) {
                                Text(stringResource(action), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                            }
                        }
                    }
                }
            }
        }
        if (dialog == R.string.settings || dialog == R.string.chapter_rules) {
            ReaderSettings(model, prefs, { dialog = R.string.chapter_rules }, { dialog = 0 })
        }
        SnackbarHost(notice, Modifier.align(Alignment.BottomCenter).windowInsetsPadding(
            WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)).padding(bottom = if (menu) 124.dp else 16.dp))
        if (dialog == R.string.contents) DirectoryPage(model, close = { dialog = 0 }) { offset ->
            previousEnd = -1
            model.turn(offset, indicateLoading = true)
            dialog = 0
        }
    }
    when (dialog) {
        R.string.chapter_rules -> ChapterRulesDialog(model) { dialog = R.string.settings }
        R.string.layout, R.string.colors -> ReaderQuickSettings(model, prefs, dialog) { dialog = 0 }
        R.string.search -> SearchDialog(model, searchList, jump = { index ->
            jumpMatch(index)
            dialog = 0
        }, back = { closeSearchPage() }, exit = { requestSearchExit() })
    }
    if (confirmSearchExit && browsing) {
        AlertDialog(onDismissRequest = { confirmSearchExit = false },
            title = { Text(stringResource(R.string.search_restore_question)) },
            confirmButton = {
                TextButton(onClick = { finishSearch(restore = true) }) { Text(stringResource(R.string.search_restore_position)) }
            }, dismissButton = {
                TextButton(onClick = { finishSearch(restore = false) }) { Text(stringResource(R.string.search_keep_position)) }
            })
    }
}

@Composable
private fun ChapterNavigation(model: ReaderModel, jump: (Long, Boolean) -> Unit) {
    val progressDescription = stringResource(R.string.chapter_progress)
    val position = model.scrollOffset ?: model.page?.start ?: 0L
    val chapters = model.chapters
    val index = currentChapterIndex(chapters, position)
    val chapter = currentChapter(chapters, position, model.length, model.title)
    val previous = chapters.getOrNull(index - 1)
    val next = chapters.getOrNull(index + 1)
    val ready = !model.busy && model.page != null
    val canSeek = (index >= 0 || next != null) && (next != null || !model.indexing && model.indexError == null) &&
        chapter.end > chapter.start
    val size = chapter.end - chapter.start
    val initial = if (canSeek) ((position - chapter.start).toDouble() / size).toFloat().coerceIn(0f, 1f) else 0f
    var preview by remember(chapter.start, chapter.end, position, canSeek, ready) { mutableStateOf<Float?>(null) }
    val fraction = preview ?: initial

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { previous?.let { jump(it.offset, false) } }, enabled = ready && previous != null,
            modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp)) {
            Text(stringResource(R.string.previous_chapter), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
        Column(Modifier.weight(2f), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(activeChapterTitle(model, position), Modifier.weight(1f).testTag("menu-current-chapter"),
                    maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall)
                if (canSeek) Text(stringResource(R.string.percent, (fraction * 100).roundToInt()), style = MaterialTheme.typography.labelSmall)
            }
            Slider(fraction, { preview = it }, enabled = ready && canSeek,
                onValueChangeFinished = {
                    val selected = preview
                    preview = null
                    if (ready && canSeek && selected != null && selected != initial) {
                        val offset = chapter.start + (selected.toDouble() * size).roundToLong()
                        // 从章节结束边界向后取正文，避免落在下一章或只显示尾部换行。
                        if (offset >= chapter.end - 1) jump(chapter.end, true)
                        else if (offset != position) jump(offset, false)
                    }
                },
                modifier = Modifier.fillMaxWidth().testTag("chapter-progress").semantics {
                    contentDescription = progressDescription
                })
        }
        TextButton(onClick = { next?.let { jump(it.offset, false) } }, enabled = ready && next != null,
            modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp)) {
            Text(stringResource(R.string.next_chapter), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
    }
}

@Composable
private fun ColumnScope.PagedText(
    model: ReaderModel, page: com.zkryn.reader.reader.Page, prefs: ReadingPreferences,
    previousEnd: Long, setPreviousEnd: (Long) -> Unit,
    ink: Color, setVolumeTurn: ((Boolean) -> Unit) -> Unit, openMenu: () -> Unit,
    openDialog: (Int) -> Unit, windowWidth: Int, setPageMotion: (PageTurnMotion?) -> Unit, hitColor: Color
) {
    val density = LocalDensity.current
    val context = LocalContext.current
    val readyDescription = stringResource(R.string.text_ready)
    val loadingDescription = stringResource(R.string.loading_text)
    val menuDescription = stringResource(R.string.reading_menu)
    val layoutPrefs = prefs.forLayout()
    fun createEngine() = with(density) { ChineseLayout(layoutPrefs, prefs.size.sp.toPx(), prefs.tracking.sp.toPx(),
        prefs.lineGap.sp.toPx(), prefs.paragraphGap.sp.toPx()) }
    val engine = remember(layoutPrefs, density) { createEngine() }
    var extent by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    var viewport by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    val revision = model.documentRevision
    val chapterList = model.chapters
    val history = remember(revision, engine, extent, chapterList) { PageTrail() }
    val animation = prefs.pageTurnAnimation
    val scope = rememberCoroutineScope()
    val motion = remember(engine, extent, viewport, revision, animation, windowWidth) { PageTurnMotion(scope) }
    DisposableEffect(motion) {
        setPageMotion(motion)
        onDispose {
            motion.reset()
            setPageMotion(null)
        }
    }
    var prepared by remember(motion, chapterList) { mutableStateOf<PreparedPage?>(null) }
    val backwards = previousEnd == page.end
    val searchOffset = model.searchLandingFor(page)?.offset
    val edge = if (backwards) page.end else page.start
    var window by remember(page, backwards) { mutableStateOf(page) }
    var requested by remember(page, backwards) {
        mutableIntStateOf(page.text.length.coerceAtLeast(if (model.isEpub) 1024 else 360))
    }
    val windowHeadings = remember(window, model.chapters) { headingRanges(model.chapters, window.start, window.text.length) }
    val windowContinues = window.end < model.length && model.chapters.binarySearchBy(window.end) { it.offset } < 0
    val imageHeight = if (model.isEpub) extent.height else 0
    val reusable = prepared?.takeIf { it.window === window && it.backwards == backwards }
    val plan = remember(window, engine, extent.width, windowHeadings, windowContinues, imageHeight, reusable) {
        if (reusable != null) reusable.plan
        else if (extent.width == 0) ChineseLayout.Plan(emptyList(), 0f)
        else engine.plan(window.text, !window.paragraphStart, windowHeadings, extent.width, windowContinues,
            model.epubDecorations(window.start, window.images), imageHeight)
    }
    val reverseFromHead = backwards && model.localTxtReflow && isChapterHead(window.start, chapterList)
    val visible = remember(window, plan, backwards, extent, reverseFromHead, searchOffset) {
        if (extent.height == 0) window
        else searchOffset?.let { fitSearchPage(window, plan, it, extent.height) }
            ?: fitPage(window, plan, backwards, extent.height, reverseFromHead)
    }
    val adjacentEdge = if (backwards) window.start else window.end
    val hasChapterBoundary = remember(model.chapters, adjacentEdge) {
        model.chapters.binarySearchBy(adjacentEdge) { it.offset } >= 0
    }
    val terminal = hasChapterBoundary || if (backwards) window.start == 0L
        else window.end >= model.length && !model.indexing
    val fittedBoundary = if (backwards) visible.start else visible.end
    val needsMore = extent.width > 0 && extent.height > 0 && !terminal && fittedBoundary == adjacentEdge
    LaunchedEffect(page, backwards, needsMore, adjacentEdge, model.length, model.chapters, searchOffset) {
        if (needsMore && (backwards || window.end < model.length)) {
            try {
                requested = (requested * 2).coerceAtLeast(1024)
                val expanded = if (searchOffset == null) model.paginationWindow(edge, backwards, requested) else {
                    val tail = model.paginationWindow(window.end, false, requested)
                    if (tail.start != window.end || tail.text.isEmpty()) window else Page(window.text + tail.text,
                        window.start, tail.end, window.paragraphStart, window.images + tail.images)
                }
                if (expanded != window) window = expanded
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                throw cancel
            } catch (failure: Exception) {
                model.error = context.getString(R.string.more_text_failed, context.failureText(failure, R.string.read_file_failed))
            }
        }
    }
    val chapter = currentChapter(model.chapters, visible.start, model.length, model.title)
    val chapterCache = remember(revision, extent, engine, model.chapters) {
        linkedMapOf<ReadingChapter, List<Long>>()
    }
    var chapterPages by remember(revision, extent, engine, model.chapters, chapter) { mutableStateOf(chapterCache[chapter].orEmpty()) }
    val ordinal = chapterPages.binarySearch(visible.start)
    val countedPage = ordinal >= 0 && (chapterPages.getOrNull(ordinal + 1) ?: chapter.end) == visible.end
    val anchor = model.pagedReflowAnchor
    var provisional by remember(revision, engine, extent) { mutableStateOf<ProvisionalReflow?>(null) }
    LaunchedEffect(chapterList, page, model.indexing) {
        val saved = provisional ?: return@LaunchedEffect
        if (model.page === saved.window && !model.busy && model.pagedReflowAnchor == null) {
            val index = currentChapterIndex(chapterList, saved.anchor)
            val head = chapterList.getOrNull(index)
            val end = chapterList.getOrNull(index + 1)?.offset
            if (head != saved.head && (head?.headingLength ?: 0) > 0 ||
                (head?.offset ?: 0L) > saved.visibleStart || end != null && end < saved.visibleEnd) {
                model.pagedReflowAnchor = saved.anchor
            }
        }
        if (model.page !== saved.window || !model.indexing || model.pagedReflowAnchor != null) provisional = null
    }
    LaunchedEffect(revision, extent, engine, model.chapters, chapter, model.indexing, visible.start, visible.end, needsMore, anchor, searchOffset) {
        if (searchOffset == null && anchor == null && !model.indexing && !countedPage && !needsMore && visible.end > visible.start && extent.width > 0 && extent.height > 0 && chapter.end > chapter.start) {
            delay(250)
            val counter = createEngine()
            val headings = model.chapters
            try {
                val counted = model.chapterPageStarts(chapter.start, chapter.end, visible) { chunk, reverse ->
                    val measured = counter.plan(chunk.text, !chunk.paragraphStart, headingRanges(headings, chunk.start, chunk.text.length), extent.width,
                        decoration = model.epubDecorations(chunk.start, chunk.images), imageHeight = imageHeight)
                    fitPage(chunk, measured, reverse, extent.height, reverse && model.localTxtReflow && isChapterHead(chunk.start, headings))
                }
                chapterCache[chapter] = counted
                if (chapterCache.size > 4) chapterCache.remove(chapterCache.keys.first())
                chapterPages = counted
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                throw cancel
            } catch (failure: Exception) {
                android.util.Log.w("ReaderFooter", "章节页数计算失败", failure)
            }
        }
    }

    val generation = model.settingsLayoutRevision
    LaunchedEffect(anchor, extent, engine, chapterList, model.busy, revision) {
        if (anchor == null || extent.width <= 0 || extent.height <= 0 || model.busy) return@LaunchedEffect
        snapshotFlow { !model.indexing || model.length > anchor }.first { it }
        val length = model.length
        if (length == 0L) {
            model.pagedReflowAnchor = null
            return@LaunchedEffect
        }
        val position = anchor.coerceIn(0, length - 1)
        val start = currentChapter(chapterList, position, length, model.title).start
        val local = !model.isEpub && position - start > TXT_REFLOW_HEAD_LIMIT
        val size = extent
        val worker = createEngine()
        try {
            val priorPages = linkedMapOf<Long, Long>()
            val result = withContext(Dispatchers.Default) {
                var at = if (local) {
                    val prefix = model.paginationWindow(position, true, TXT_REFLOW_LOOKBEHIND, chapterList)
                    // 优先从完整段落开始。超长单段落使用窗口内部的字形簇边界。
                    val newline = prefix.text.indexOf('\n')
                    val cut = if (newline >= 0 && newline + 1 <= prefix.text.length / 2) newline + 1
                        else android.icu.text.BreakIterator.getCharacterInstance(java.util.Locale.ROOT).run {
                            setText(prefix.text)
                            following(0).takeIf { it != android.icu.text.BreakIterator.DONE } ?: 0
                        }
                    maxOf(start, prefix.start + cut)
                } else start
                val firstOffset = at
                var limit = 1024
                var chunk: Page
                var fitted: Page
                while (true) {
                    currentCoroutineContext().ensureActive()
                    chunk = model.paginationWindow(at, false, limit, chapterList)
                    check(chunk.start == at && chunk.end > at) { throw UserMessage(R.string.reflow_no_text_advance) }
                    val knownBoundary = chapterList.binarySearchBy(chunk.end) { it.offset } >= 0
                    val continues = !knownBoundary && (chunk.end < model.length || model.indexing)
                    val layout = worker.plan(chunk.text, !chunk.paragraphStart,
                        headingRanges(chapterList, at, chunk.text.length), size.width, continues,
                        model.epubDecorations(at, chunk.images), imageHeight)
                    fitted = fitPage(chunk, layout, false, size.height)
                    if (continues && fitted.end == chunk.end) {
                        if (chunk.end >= model.length && model.indexing) {
                            snapshotFlow { !model.indexing || model.length > chunk.end }.first { it }
                        }
                        limit = Math.multiplyExact(limit, 2)
                        continue
                    }
                    if (position < fitted.end) break
                    check(fitted.end > at) { throw UserMessage(R.string.reflow_no_page_advance) }
                    priorPages[fitted.end] = at
                    at = fitted.end
                    limit = 1024
                }
                if (android.util.Log.isLoggable("TxtReflowWindow", android.util.Log.DEBUG) && !model.isEpub) {
                    android.util.Log.d("TxtReflowWindow",
                        "anchor=$position start=$firstOffset fittedPages=${priorPages.size + 1}")
                }
                chunk to fitted
            }
            if (model.pagedReflowAnchor == anchor && model.settingsLayoutRevision == generation &&
                model.chapters == chapterList && model.documentRevision == revision && !model.busy) {
                priorPages.forEach { (end, at) -> history.rememberPrevious(end, TurnTarget(at)) }
                model.localTxtReflow = local
                setPreviousEnd(-1)
                model.showPage(result.first, result.second)
                provisional = if (!model.isEpub && model.indexing) ProvisionalReflow(
                    checkNotNull(model.page), position, result.second.start, result.second.end,
                    chapterList.getOrNull(currentChapterIndex(chapterList, position))
                ) else null
                model.pagedReflowAnchor = null
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            model.error = context.getString(R.string.reflow_failed, context.failureText(error, R.string.read_file_failed))
            model.pagedReflowAnchor = null
        }
    }
    val ready = anchor == null && extent.height > 0 && !needsMore
    LaunchedEffect(visible, ready, model.busy) {
        if (ready && !model.busy) {
            model.track(visible.start)
            model.saveScroll(visible.end)
            if (animation == PageTurnAnimation.NONE) model.prefetchNext(visible.end)
        }
    }
    LaunchedEffect(visible.end, ready, model.indexing, animation) {
        if (animation == PageTurnAnimation.NONE && ready && !model.indexing) model.prefetchNext(visible.end)
    }
    val forward = visible.end < model.length
    val backward = visible.start > 0
    val isEpub = model.isEpub
    val drawing = remember(plan, visible, window, extent, isEpub, chapterList, model.length, reusable, ready) {
        if (extent.height <= 0 || needsMore) null else reusable?.drawing ?: pageDrawing(window, visible, plan, extent.width, extent.height,
            engine.baselineStep, isEpub, chapterList, model.length)
    }
    val currentSheet = drawing?.let { TurnSheet(it, visible, if (countedPage) chapterPages else emptyList()) }
    fun sheetFor(neighbour: PreparedPage): TurnSheet {
        val pageChapter = currentChapter(chapterList, neighbour.visible.start, model.length, model.title)
        val starts = chapterCache[pageChapter].orEmpty()
        val index = starts.binarySearch(neighbour.visible.start)
        val matches = index >= 0 && (starts.getOrNull(index + 1) ?: pageChapter.end) == neighbour.visible.end
        return TurnSheet(neighbour.drawing, neighbour.visible, if (matches) starts else emptyList())
    }
    val neighbours = remember(motion, chapterList, visible.start, visible.end) { PageNeighbours() }
    val previews = neighbours.ready
    var previousPreview by remember(motion, chapterList) { mutableStateOf<PreparedPage?>(null) }
    DisposableEffect(neighbours) { onDispose { neighbours.pending.values.forEach { it.cancel() } } }
    fun prepare(next: Boolean): Deferred<PreparedPage?> = neighbours.pending.getOrPut(next) {
        val target = history.target(visible, next)
        val available = model.length
        val indexing = model.indexing
        val measuredSize = extent
        val cached = previousPreview?.takeIf {
            !next && !target.backwards && it.visible.start == target.offset && it.visible.end == visible.start
        }
        val worker = if (cached == null) createEngine() else null
        scope.async(start = CoroutineStart.LAZY) {
            try {
                (cached ?: withContext(Dispatchers.Default) {
                    preparePage(model, checkNotNull(worker), target, chapterList, available, indexing,
                        measuredSize.width, measuredSize.height, isEpub)
                })?.also {
                    previews[next] = it
                    motion.reveal(sheetFor(it), next)
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                null
            }
        }.apply { start() }
    }
    LaunchedEffect(neighbours, ready, forward) {
        if (animation != PageTurnAnimation.NONE && ready && forward && drawing != null) prepare(true)
    }
    var waiting by remember(revision, animation) { mutableStateOf(false) }
    val queued = remember(revision, animation) { mutableStateListOf<Boolean>() }
    fun recordTurn(next: Boolean, target: TurnTarget) {
        val replay = if (searchOffset == null) TurnTarget(edge, backwards) else TurnTarget(visible.start)
        if (next) history.rememberPrevious(visible.end, replay)
        else history.rememberNext(visible.start, replay)
        setPreviousEnd(if (target.backwards) target.offset else -1)
    }
    val requestTurn: (Boolean, Float) -> Unit = { next, drag ->
        if (animation != PageTurnAnimation.NONE && (waiting || model.page !== page || model.busy || !ready)) {
            if (queued.size < 8) queued.add(next)
        } else if (!model.busy && ready && (if (next) forward else backward)) {
            val target = history.target(visible, next)
            if (animation == PageTurnAnimation.NONE || currentSheet == null) {
                recordTurn(next, target)
                model.turn(target.offset, backwards = target.backwards)
            } else {
                waiting = true
                scope.launch {
                    try {
                        val incoming = (previews[next] ?: prepare(next).await())?.takeIf {
                            if (next) it.visible.start > visible.start else it.visible.start < visible.start
                        }
                        if (model.page === page && !model.busy) {
                            recordTurn(next, target)
                            if (incoming == null) {
                                motion.reset()
                                model.turn(target.offset, backwards = target.backwards)
                            } else {
                                previousPreview = if (next && !backwards && searchOffset == null) PreparedPage(window, plan, visible, currentSheet.drawing, false)
                                    else null
                                motion.settle(currentSheet, sheetFor(incoming), next, commit = true, start = drag)
                                prepared = incoming
                                model.showPage(incoming.window, incoming.visible)
                            }
                        } else motion.reset()
                    } catch (cancel: CancellationException) {
                        currentCoroutineContext().ensureActive()
                        if (model.page === page && queued.size < 8) queued.add(0, next)
                    } finally {
                        waiting = false
                    }
                }
            }
        }
    }
    val currentTurn by rememberUpdatedState(requestTurn)
    LaunchedEffect(page, ready, waiting, model.busy, queued.size) {
        if (!waiting && ready && !model.busy && model.page === page && queued.isNotEmpty()) {
            currentTurn(queued.removeAt(0), 0f)
        }
    }
    val dragPage by rememberUpdatedState<(Float) -> Unit> { distance ->
        if (animation != PageTurnAnimation.NONE && currentSheet != null && !waiting && !model.busy && model.page === page) {
            val next = distance < 0
            if (distance == 0f || !(if (next) forward else backward)) {
                motion.reset()
            } else {
                prepare(next)
                motion.drag(currentSheet, previews[next]?.let(::sheetFor), next, abs(distance) / windowWidth.coerceAtLeast(1))
            }
        }
    }
    val releaseDrag by rememberUpdatedState<(Float, Boolean) -> Unit> { distance, commit ->
        val next = distance < 0
        val fraction = (abs(distance) / windowWidth.coerceAtLeast(1)).coerceIn(0f, 1f)
        if (commit && (if (next) forward else backward)) {
            currentTurn(next, fraction)
        } else if (animation != PageTurnAnimation.NONE && currentSheet != null && !waiting && !model.busy &&
            (if (next) forward else backward) && fraction > 0f) {
            motion.settle(currentSheet, previews[next]?.let(::sheetFor), next, commit = false, start = fraction)
        }
    }
    var selection by remember(visible, drawing) { mutableStateOf<BodySelection?>(null) }
    val longPress by rememberUpdatedState<(androidx.compose.ui.geometry.Offset) -> BodySelection?> { pos ->
        selection = drawing?.plan?.select(visible.text, pos.x, pos.y,
            with(density) { prefs.horizontalMargin.dp.toPx().roundToInt().toFloat() },
            with(density) { prefs.topMargin.dp.toPx().roundToInt().toFloat() }, drawing.extra,
            extent.height + with(density) { prefs.topMargin.dp.roundToPx() }, visible.start)
        if (selection == null) openMenu()
        selection
    }
    val keyTurn: (Boolean) -> Unit = remember { { forward -> currentTurn(forward, 0f) } }
    SideEffect { setVolumeTurn(keyTurn) }
    val tap by rememberUpdatedState<(Float, Float) -> Unit> { x, y ->
        when (prefs.area(x, y)) {
            TapAction.PREVIOUS -> currentTurn(false, 0f)
            TapAction.NEXT -> currentTurn(true, 0f)
            TapAction.MENU -> openMenu()
            TapAction.SETTINGS -> if (!model.busy) openDialog(R.string.settings)
            TapAction.DIRECTORY -> if (!model.busy) openDialog(R.string.contents)
            TapAction.NONE -> Unit
        }
    }
    Box(Modifier.weight(1f).fillMaxWidth().clipToBounds().testTag("paged-viewport").onSizeChanged { viewport = it }) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth().testTag("paged-body")
                .semantics {
                    stateDescription = if (ready && !model.busy) readyDescription else loadingDescription
                    if (ready) readingRange = visible.start until visible.end
                    onClick(menuDescription) { openMenu(); true }
                }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        down.consume()
                        val ended = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                            val up = waitForUpOrCancellation()
                            if (up != null) {
                                up.consume()
                                tap(up.position.x / size.width, up.position.y / size.height)
                            }
                            true
                        }
                        if (ended == true || currentEvent.changes.size != 1) return@awaitEachGesture
                        val selected = longPress(down.position)
                        try {
                            do {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                event.changes.forEach { it.consume() }
                                val pointer = event.changes.singleOrNull()
                                if (pointer == null || pointer.id != down.id) {
                                    selected?.dragging = false
                                    while (currentEvent.changes.any { it.pressed }) {
                                        awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                                    }
                                    break
                                }
                                if (selected != null && pointer.pressed &&
                                    (selected.dragging || (pointer.position - down.position).getDistance() >= viewConfiguration.touchSlop)) {
                                    if (!selected.dragging) selected.beginDrag()
                                    selected.moveDrag(pointer.position)
                                }
                            } while (pointer.pressed)
                        } finally { selected?.dragging = false }
                    }
                }.pointerInput(Unit) {
                    var distance = 0f
                    detectHorizontalDragGestures(onDragStart = { distance = 0f }, onDragEnd = {
                        releaseDrag(distance, abs(distance) >= 40.dp.toPx())
                    }, onDragCancel = {
                        releaseDrag(distance, false)
                    }) { change, dx ->
                        change.consume()
                        distance += dx
                        dragPage(distance)
                    }
                }.padding(start = prefs.horizontalMargin.dp, end = prefs.horizontalMargin.dp,
                    top = prefs.topMargin.dp, bottom = prefs.bottomMargin.dp).onSizeChanged { extent = it }) {
                if (drawing != null && extent.width > 0) {
                    if (window.text.isEmpty()) Text(stringResource(R.string.empty_file), color = ink)
                    else androidx.compose.foundation.Canvas(Modifier.fillMaxSize().semantics {
                        this[PageRowsKey] = drawing.plan.rows
                        this[PageLineGapKey] = drawing.extra
                        text = androidx.compose.ui.text.AnnotatedString(projectBody(visible.text.removeSuffix("\n"), !visible.paragraphStart, prefs.indent > 0).text)
                    }) {
                        drawing.draw(this, ink, visible, model.searchResults.takeIf { model.searchOrigin != null }, hitColor)
                    }
                }
            }
            ReaderFooter(model, ink, prefs.horizontalMargin, continuous = false,
                position = visible.start, end = if (ready) visible.end else visible.start, pages = if (countedPage) chapterPages else emptyList())
        }
        selection?.let { selected ->
            SelectionLayer(selected, ink, { selection = null }, {
                model.searchSelection(it)
                openDialog(R.string.search)
            }, !model.indexing && !model.busy, model::selectionWordContext)
        }
    }
}

private data class TurnTarget(val offset: Long, val backwards: Boolean = false)

private data class ProvisionalReflow(
    val window: Page, val anchor: Long, val visibleStart: Long, val visibleEnd: Long, val head: Chapter?
)

// 正常合成分段约 12,000 个位置。远离章首时，只重建锚点附近的页界。
private const val TXT_REFLOW_HEAD_LIMIT = 12_000
private const val TXT_REFLOW_LOOKBEHIND = 1024

private class PageTrail {
    private val previous = linkedMapOf<Long, TurnTarget>()
    private val next = linkedMapOf<Long, TurnTarget>()

    fun target(page: Page, forward: Boolean): TurnTarget =
        if (forward) next[page.end] ?: TurnTarget(page.end)
        else previous[page.start] ?: TurnTarget(page.start, backwards = true)

    fun rememberPrevious(end: Long, target: TurnTarget) = store(previous, end, target)
    fun rememberNext(start: Long, target: TurnTarget) = store(next, start, target)

    private fun store(map: LinkedHashMap<Long, TurnTarget>, offset: Long, target: TurnTarget) {
        map[offset] = target
        if (map.size > 128) map.remove(map.keys.first())
    }
}

private data class PreparedPage(
    val window: Page, val plan: ChineseLayout.Plan, val visible: Page, val drawing: PageDrawing, val backwards: Boolean
)

private class PageNeighbours {
    val pending = mutableMapOf<Boolean, Deferred<PreparedPage?>>()
    val ready = mutableMapOf<Boolean, PreparedPage>()
}

private const val MAX_SPECULATIVE_PAGE_CHARS = 16 * 1024

private suspend fun preparePage(
    model: ReaderModel, engine: ChineseLayout, target: TurnTarget, chapters: List<Chapter>,
    length: Long, indexing: Boolean, width: Int, height: Int, isEpub: Boolean
): PreparedPage? {
    var limit = 1024
    while (true) {
        val window = model.paginationWindow(target.offset, target.backwards, limit)
        if (window.text.isEmpty()) return null
        val continues = window.end < length && chapters.binarySearchBy(window.end) { it.offset } < 0
        val plan = engine.plan(window.text, !window.paragraphStart, headingRanges(chapters, window.start, window.text.length),
            width, continues, model.epubDecorations(window.start, window.images), if (isEpub) height else 0)
        val visible = fitPage(window, plan, target.backwards, height,
            target.backwards && model.localTxtReflow && isChapterHead(window.start, chapters))
        val boundary = if (target.backwards) window.start else window.end
        val terminal = chapters.binarySearchBy(boundary) { it.offset } >= 0 ||
            if (target.backwards) window.start == 0L else window.end >= length && !indexing
        val fitted = if (target.backwards) visible.start else visible.end
        if (terminal || fitted != boundary) {
            val drawing = pageDrawing(window, visible, plan, width, height, engine.baselineStep, isEpub, chapters, length)
            return PreparedPage(window, plan, visible, drawing, target.backwards)
        }
        if (!target.backwards && window.end >= length || limit >= MAX_SPECULATIVE_PAGE_CHARS) return null
        limit *= 2
    }
}

private fun pageDrawing(
    window: Page, visible: Page, plan: ChineseLayout.Plan, width: Int, height: Int,
    baseline: Float, isEpub: Boolean, chapters: List<Chapter>, length: Long
): PageDrawing {
    val selected = plan.rows.filter { window.start + it.end > visible.start && window.start + it.end <= visible.end }
    val top = selected.firstOrNull()?.top ?: 0f
    val shift = (window.start - visible.start).toInt()
    val rows = selected.map {
        it.copy(start = it.start + shift, end = it.end + shift,
            top = it.top - top, baseline = it.baseline - top, bottom = it.bottom - top)
    }
    val pagePlan = ChineseLayout.Plan(rows, rows.lastOrNull()?.bottom ?: 0f)
    val chapterIndex = chapters.binarySearchBy(visible.start) { it.offset }
    val chapter = chapters.getOrNull(if (chapterIndex >= 0) chapterIndex else -chapterIndex - 1)
    if (chapter?.isVolume == true && chapter.offset in visible.start until visible.end &&
        chapter.offset + chapter.headingLength <= visible.end && rows.isNotEmpty()) {
        val start = (chapter.offset - visible.start).toInt()
        val end = start + chapter.headingLength
        if (start < end && end <= visible.text.length &&
            visible.text.substring(0, start).isBlank() && visible.text.substring(end).isBlank()) {
            // 绘制、选区和搜索高亮共用移动后的行坐标。
            val dy = ((height - pagePlan.height) / 2f).coerceAtLeast(0f)
            val centered = rows.map { row ->
                val left = row.runs.minOf { it.x }
                val right = row.runs.maxOf { it.x + it.shape.advance }
                val dx = (width - left - right) / 2f
                row.copy(top = row.top + dy, baseline = row.baseline + dy, bottom = row.bottom + dy,
                    runs = row.runs.map { it.copy(x = it.x + dx) })
            }
            return PageDrawing(ChineseLayout.Plan(centered, pagePlan.height + dy), 0f, volumeTitle = true)
        }
    }
    val display = if (isEpub) pagePlan.centerEpubImages(width) else pagePlan
    val ordinary = visible.end < length && chapters.binarySearchBy(visible.end) { it.offset } < 0
    val hasImage = isEpub && rows.any { row -> row.runs.any { it.shape.image != null } }
    return PageDrawing(display, display.bottomSpacing(height, baseline, ordinary && !hasImage))
}

@Composable
private fun DirectoryButton(model: ReaderModel, modifier: Modifier, open: () -> Unit) {
    val description = stringResource(if (model.indexing) R.string.indexing_contents else R.string.contents_ready)
    TextButton(onClick = open, enabled = !model.busy, contentPadding = menuButtonPadding, modifier = modifier.semantics {
        stateDescription = description
    }) { Text(stringResource(R.string.contents), textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
}

private val menuButtonPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp)

private fun isChapterHead(offset: Long, chapters: List<Chapter>) =
    offset == 0L || chapters.binarySearchBy(offset) { it.offset } >= 0

private fun fitSearchPage(window: Page, plan: ChineseLayout.Plan, offset: Long, height: Int): Page? {
    val hit = plan.rows.indexOfFirst { window.start + it.end > offset }
    if (hit < 0) return null
    val row = plan.rows[hit]
    val ideal = (row.top + row.bottom - height) / 2f
    var first = hit
    for (i in hit - 1 downTo 0) {
        val top = plan.rows[i].top
        if (row.bottom - top > height || abs(top - ideal) > abs(plan.rows[first].top - ideal)) break
        first = i
    }
    val top = plan.rows[first].top
    val last = plan.rows.lastOrNull { it.bottom - top <= height }?.takeIf { it.end >= row.end } ?: row
    val start = plan.rows.getOrNull(first - 1)?.end ?: 0
    return Page(window.text.substring(start, last.end), window.start + start, window.start + last.end,
        if (start == 0) window.paragraphStart else window.text[start - 1] == '\n')
}

private fun fitPage(window: Page, plan: ChineseLayout.Plan, backwards: Boolean, height: Int, fromHead: Boolean = false): Page {
    if (plan.height <= height || plan.rows.isEmpty()) return window
    if (backwards) {
        var first = plan.rows.firstOrNull { plan.height - it.top <= height } ?: plan.rows.last()
        // 未访问过的反向页若给章首只留下很短的前缀，在两页都放得下的行界中平分。
        if (fromHead && first.top < height * .5f) {
            val middle = plan.height * .5f
            first = plan.rows.withIndex().filter { (i, row) ->
                i > 0 && plan.rows[i - 1].bottom <= height && plan.height - row.top <= height
            }.minByOrNull { abs(it.value.top - middle) }?.value ?: first
        }
        val cut = first.start
        return Page(window.text.substring(cut), window.start + cut, window.end,
            if (cut == 0) window.paragraphStart else window.text[cut - 1] == '\n')
    }
    val last = plan.rows.lastOrNull { it.bottom <= height } ?: plan.rows.first()
    return Page(window.text.substring(0, last.end), window.start, window.start + last.end, window.paragraphStart)
}
