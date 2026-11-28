package com.zkryn.reader.ui.reader

import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import android.os.Bundle
import android.os.Build
import android.view.KeyEvent
import android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.delay
import androidx.compose.ui.semantics.text
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.platform.testTag
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import androidx.activity.compose.BackHandler
import androidx.compose.ui.semantics.onClick
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.semantics.selected
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.layout.onSizeChanged
import androidx.core.view.WindowCompat
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zkryn.reader.reader.Page
import com.zkryn.reader.reader.Chapter
import com.zkryn.reader.reader.headingRanges
import com.zkryn.reader.ui.theme.ZReaderTheme

internal val PageRowsKey = SemanticsPropertyKey<List<ChineseLayout.Row>>("ReadingRows")
internal val PageLineGapKey = SemanticsPropertyKey<Float>("ReadingPageExtraGap")
internal val ReadingRangeKey = SemanticsPropertyKey<LongRange>("ReadingSourceRange")
private var SemanticsPropertyReceiver.readingRange by ReadingRangeKey

class ReaderActivity : ComponentActivity() {
    private val model: ReaderModel by viewModels()
    private var volumeTurn: ((Boolean) -> Unit)? = null
    private var readerInForeground = false

    internal companion object {
        const val AUTO_RESUME_EXTRA = "autoResume"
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
        readerInForeground = true
        updateScreenAwake(model.preferencesLoaded && model.preferences.keepScreenOn)
    }

    override fun onPause() {
        readerInForeground = false
        window.clearFlags(FLAG_KEEP_SCREEN_ON)
        model.saveScroll()
        super.onPause()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent.getStringExtra("bookUri") ?: return finish()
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
    var dialog by rememberSaveable { mutableStateOf("") }
    var menu by rememberSaveable { mutableStateOf(false) }
    BackHandler(menu) { menu = false }
    val prefs = model.preferences
    val continuous = prefs.continuous
    val page = model.page
    var previousEnd by remember(model.settingsLayoutRevision) { mutableLongStateOf(-1L) }
    val palette = MaterialTheme.colorScheme
    val paper = prefs.backgroundRgb?.let { Color(it or (0xff shl 24)) }
        ?: palette.surface
    val ink = prefs.textRgb?.let { Color(it or (0xff shl 24)) }
        ?: palette.onSurface
    var continuousView by remember { mutableStateOf<ContinuousText?>(null) }
    var pagedTurn by remember { mutableStateOf<((Boolean) -> Unit)?>(null) }
    val currentTurn by rememberUpdatedState(pagedTurn)
    SideEffect {
        val surfacePage = menu || dialog == "设置" || dialog == "章节识别"
        updateSystemBars(if (surfacePage) palette.surface else paper, if (surfacePage) palette.surface else paper)
        if (prefs.volumePages && dialog.isEmpty() && !menu && page != null) setVolume { forward ->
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
    Box(Modifier.fillMaxSize()) {
        Scaffold(containerColor = paper, contentWindowInsets = WindowInsets.safeDrawing) { padding ->
            Box(Modifier.fillMaxSize().padding(padding)) {
                Column(Modifier.fillMaxSize()) {
                    if (page == null) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            if (!model.busy) TextButton(onClick = { model.rebuild(null, null) }) { Text("重新读取") }
                        }
                    } else {
                        val pageHistory = remember(model.documentRevision, model.settingsLayoutRevision) { linkedMapOf<Long, Long>() }
                        if (continuous) key(page) {
                            androidx.compose.ui.viewinterop.AndroidView(
                                factory = { ContinuousText(it, model, page) { menu = true }.also { view -> continuousView = view } },
                                update = { it.configure(prefs, ink.toArgb(), model.length, model.chapters, model.previewAnchor) },
                                modifier = Modifier.weight(1f).fillMaxWidth()
                            )
                            ReaderFooter(model, ink, prefs.horizontalMargin, continuous = true)
                        } else {
                            PagedText(model, page, prefs, pageHistory, previousEnd, { previousEnd = it }, ink,
                                { action -> pagedTurn = action }, { menu = true }, { dialog = it })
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
        }
        if (menu) {
            Box(Modifier.matchParentSize().clickable(onClickLabel = "关闭阅读菜单") { menu = false })
            Surface(Modifier.align(Alignment.TopCenter).fillMaxWidth().testTag("reader-menu-top"), color = palette.surface) {
                Row(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
                    verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = back) { Text("返回") }
                    Text(model.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    TextButton(onClick = { menu = false; dialog = "阅读工具" }, enabled = !model.busy && page != null) { Text("更多") }
                }
            }
            Surface(Modifier.align(Alignment.BottomCenter).fillMaxWidth().testTag("reader-menu-bottom"), color = palette.surface) {
                Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))) {
                    ChapterNavigation(model) { offset, backwards ->
                        menu = false
                        previousEnd = if (backwards && !continuous) offset else -1
                        model.turn(offset, backwards = backwards, indicateLoading = true)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        DirectoryButton(model) { menu = false; dialog = "目录" }
                        TextButton(onClick = { menu = false; dialog = "排版" }, enabled = !model.busy) { Text("排版") }
                        TextButton(onClick = { menu = false; dialog = "配色" }, enabled = !model.busy) { Text("配色") }
                        TextButton(onClick = { menu = false; dialog = "设置" }, enabled = !model.busy) { Text("设置") }
                    }
                }
            }
        }
        if (dialog == "设置" || dialog == "章节识别") {
            ReaderSettings(model, prefs, { dialog = "章节识别" }, { dialog = "" })
        }
    }
    when (dialog) {
        "目录" -> AlertDialog(onDismissRequest = { dialog = "" }, title = { Text("章节目录") }, text = {
            Column {
                if (model.indexing) Text("正在建立目录，可继续阅读。")
                model.indexError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (model.chapters.isEmpty() && !model.indexing && model.indexError == null) {
                    Text("没有可用目录")
                }
                val anchor = remember { model.scrollOffset ?: model.page?.start ?: 0L }
                val selectedIndex = currentChapterIndex(model.chapters, anchor)
                val listState = rememberLazyListState(initialFirstVisibleItemIndex = selectedIndex.coerceAtLeast(0))
                LaunchedEffect(selectedIndex) {
                    if (selectedIndex >= 0) listState.scrollToItem(selectedIndex)
                }
                if (model.chapters.isNotEmpty()) LazyColumn(state = listState) {
                    items(model.chapters, key = { it.offset }) { chapter ->
                        val selected = model.chapters.getOrNull(selectedIndex)?.offset == chapter.offset
                        val colors = MaterialTheme.colorScheme
                        Text(chapter.title, Modifier.fillMaxWidth().semantics { this.selected = selected }
                            .background(if (selected) colors.secondaryContainer else Color.Transparent).clickable {
                            previousEnd = -1
                            model.turn(chapter.offset, indicateLoading = true)
                            dialog = ""
                        }.padding(horizontal = 12.dp, vertical = 12.dp),
                            color = if (selected) colors.onSecondaryContainer else colors.onSurface)
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { dialog = "" }) { Text("关闭") } })
        "章节识别" -> ChapterRulesDialog(model) { dialog = "设置" }
        "排版", "配色" -> ReaderQuickSettings(model, prefs, dialog) { dialog = "" }
        "阅读工具", "搜索", "书签" -> ReaderTools(model, dialog, { dialog = it }, { offset ->
            previousEnd = -1
            model.turn(offset, indicateLoading = true)
            dialog = ""
        }) { dialog = "" }
    }
}

@Composable
private fun ChapterNavigation(model: ReaderModel, jump: (Long, Boolean) -> Unit) {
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
    var fraction by remember(chapter.start, chapter.end, position, canSeek) { mutableFloatStateOf(initial) }
    val preview = "${(fraction * 100).roundToInt()}%"

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { previous?.let { jump(it.offset, false) } }, enabled = ready && previous != null) {
            Text("上一章")
        }
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            if (canSeek) Text(preview, style = MaterialTheme.typography.labelSmall)
            Slider(fraction, { fraction = it }, enabled = ready && canSeek,
                onValueChangeFinished = {
                    if (ready && canSeek && fraction != initial) {
                        val offset = chapter.start + (fraction.toDouble() * size).roundToLong()
                        // 从章节结束边界向后取正文，避免落在下一章或只显示尾部换行。
                        if (offset >= chapter.end - 1) jump(chapter.end, true)
                        else if (offset != position) jump(offset, false)
                    }
                },
                modifier = Modifier.fillMaxWidth().testTag("chapter-progress").semantics {
                    contentDescription = "章节进度"
                })
        }
        TextButton(onClick = { next?.let { jump(it.offset, false) } }, enabled = ready && next != null) {
            Text("下一章")
        }
    }
}

@Composable
private fun ColumnScope.PagedText(
    model: ReaderModel, page: com.zkryn.reader.reader.Page, prefs: ReadingPreferences,
    history: MutableMap<Long, Long>, previousEnd: Long, setPreviousEnd: (Long) -> Unit,
    ink: Color, setVolumeTurn: ((Boolean) -> Unit) -> Unit, openMenu: () -> Unit, openDialog: (String) -> Unit
) {
    val density = LocalDensity.current
    val layoutPrefs = prefs.copy(zones = emptyList(), backgroundRgb = null, textRgb = null, volumePages = false,
        keepScreenOn = false)
    fun createEngine() = with(density) { ChineseLayout(layoutPrefs, prefs.size.sp.toPx(), prefs.tracking.sp.toPx(),
        prefs.lineGap.sp.toPx(), prefs.paragraphGap.sp.toPx()) }
    val engine = remember(layoutPrefs, density) { createEngine() }
    var extent by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    val backwards = previousEnd == page.end
    val edge = if (backwards) page.end else page.start
    var window by remember(page, backwards) { mutableStateOf(page) }
    var requested by remember(page, backwards) {
        mutableIntStateOf(page.text.length.coerceAtLeast(if (model.isEpub) 1024 else 360))
    }
    val windowHeadings = remember(window, model.chapters) { headingRanges(model.chapters, window.start, window.text.length) }
    val windowContinues = window.end < model.length && model.chapters.binarySearchBy(window.end) { it.offset } < 0
    val imageHeight = if (model.isEpub) extent.height else 0
    val plan = remember(window, engine, extent.width, windowHeadings, windowContinues, imageHeight) {
        if (extent.width == 0) ChineseLayout.Plan(emptyList(), 0f)
        else engine.plan(window.text, !window.paragraphStart, windowHeadings, extent.width, windowContinues,
            model.epubDecorations(window.start, window.images), imageHeight)
    }
    val visible = remember(plan, backwards, extent) {
        if (extent.height == 0) window else fitPage(window, plan, backwards, extent.height)
    }
    val adjacentEdge = if (backwards) window.start else window.end
    val hasChapterBoundary = remember(model.chapters, adjacentEdge) {
        model.chapters.binarySearchBy(adjacentEdge) { it.offset } >= 0
    }
    val terminal = hasChapterBoundary || if (backwards) window.start == 0L
        else window.end >= model.length && !model.indexing
    val fittedBoundary = if (backwards) visible.start else visible.end
    val needsMore = extent.width > 0 && extent.height > 0 && !terminal && fittedBoundary == adjacentEdge
    LaunchedEffect(page, backwards, needsMore, adjacentEdge, model.length, model.chapters) {
        if (needsMore && (backwards || window.end < model.length)) {
            try {
                requested = (requested * 2).coerceAtLeast(1024)
                val expanded = model.paginationWindow(edge, backwards, requested)
                if (expanded != window) window = expanded
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                throw cancel
            } catch (failure: Exception) {
                model.error = "补读正文失败：" + failure.localizedMessage
            }
        }
    }
    val chapter = currentChapter(model.chapters, visible.start, model.length, model.title)
    val revision = model.documentRevision
    val chapterCache = remember(revision, extent, engine, model.chapters) {
        linkedMapOf<ReadingChapter, List<Long>>()
    }
    var chapterPages by remember(revision, extent, engine, model.chapters, chapter) { mutableStateOf(chapterCache[chapter].orEmpty()) }
    val ordinal = chapterPages.binarySearch(visible.start)
    val countedPage = ordinal >= 0 && (chapterPages.getOrNull(ordinal + 1) ?: chapter.end) == visible.end
    LaunchedEffect(revision, extent, engine, model.chapters, chapter, model.indexing, visible.start, visible.end, needsMore) {
        if (!model.indexing && !countedPage && !needsMore && visible.end > visible.start && extent.width > 0 && extent.height > 0 && chapter.end > chapter.start) {
            delay(250)
            val counter = createEngine()
            val headings = model.chapters
            try {
                val counted = model.chapterPageStarts(chapter.start, chapter.end, visible) { chunk, reverse ->
                    val measured = counter.plan(chunk.text, !chunk.paragraphStart, headingRanges(headings, chunk.start, chunk.text.length), extent.width,
                        decoration = model.epubDecorations(chunk.start, chunk.images), imageHeight = imageHeight)
                    fitPage(chunk, measured, reverse, extent.height)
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

    val ready = extent.height > 0 && !needsMore
    LaunchedEffect(visible, ready, model.busy) {
        if (ready && !model.busy) {
            model.track(visible.start)
            model.saveScroll(visible.end)
            model.prefetchNext(visible.end)
        }
    }
    LaunchedEffect(visible.end, ready, model.indexing) {
        if (ready && !model.indexing) model.prefetchNext(visible.end)
    }
    val forward = visible.end < model.length
    val backward = visible.start > 0
    val turn: (Boolean) -> Unit = { next ->
        if (!model.busy && ready) {
            if (next && forward) {
                history[visible.end] = visible.start
                if (history.size > 128) history.remove(history.keys.first())
                setPreviousEnd(-1)
                model.turn(visible.end)
            } else if (!next && backward) {
                val knownStart = history[visible.start]
                setPreviousEnd(if (knownStart == null) visible.start else -1)
                model.turn(knownStart ?: visible.start, backwards = knownStart == null)
            }
        }
    }
    val currentTurn by rememberUpdatedState(turn)
    val keyTurn: (Boolean) -> Unit = remember { { forward -> currentTurn(forward) } }
    SideEffect { setVolumeTurn(keyTurn) }
    val tap by rememberUpdatedState<(Float, Float) -> Unit> { x, y ->
        when (prefs.area(x, y)) {
            TapAction.PREVIOUS -> currentTurn(false)
            TapAction.NEXT -> currentTurn(true)
            TapAction.MENU -> openMenu()
            TapAction.SETTINGS -> if (!model.busy) openDialog("设置")
            TapAction.DIRECTORY -> if (!model.busy) openDialog("目录")
            TapAction.NONE -> Unit
        }
    }
    Box(Modifier.weight(1f).fillMaxWidth().testTag("paged-body")
        .semantics {
            stateDescription = if (ready && !model.busy) "正文可读" else "正在读取"
            if (ready) readingRange = visible.start until visible.end
            onClick("阅读菜单") { openMenu(); true }
        }
        .pointerInput(Unit) {
            detectTapGestures(onLongPress = { openMenu() }) { pos ->
                tap(pos.x / size.width, pos.y / size.height)
            }
        }.pointerInput(Unit) {
            var distance = 0f
            detectHorizontalDragGestures(onDragStart = { distance = 0f }, onDragEnd = {
                if (abs(distance) >= 40.dp.toPx()) currentTurn(distance < 0)
            }) { change, dx -> change.consume(); distance += dx }
        }.padding(horizontal = prefs.horizontalMargin.dp, vertical = prefs.verticalMargin.dp).onSizeChanged { extent = it }) {
        if (ready && extent.width > 0) {
            val isEpub = model.isEpub
            val rows = remember(plan, visible, window, extent.width, isEpub) {
                val selected = plan.rows.filter { window.start + it.end > visible.start && window.start + it.end <= visible.end }
                val top = selected.firstOrNull()?.top ?: 0f
                val shifted = selected.map { it.copy(start = (window.start + it.start - visible.start).toInt(), end = (window.start + it.end - visible.start).toInt(), top = it.top - top, baseline = it.baseline - top, bottom = it.bottom - top) }
                val pagePlan = ChineseLayout.Plan(shifted, shifted.lastOrNull()?.bottom ?: 0f)
                if (isEpub) pagePlan.centerEpubImages(extent.width) else pagePlan
            }
            val ordinary = visible.end < model.length && model.chapters.binarySearchBy(visible.end) { it.offset } < 0
            val hasImage = isEpub && rows.rows.any { row -> row.runs.any { it.shape.image != null } }
            val extra = rows.bottomSpacing(extent.height, engine.baselineStep, ordinary && !hasImage)
            if (window.text.isEmpty()) Text("文件为空", color = ink)
            else androidx.compose.foundation.Canvas(Modifier.fillMaxSize().semantics {
                this[PageRowsKey] = rows.rows
                this[PageLineGapKey] = extra
                text = androidx.compose.ui.text.AnnotatedString(projectBody(visible.text.removeSuffix("\n"), !visible.paragraphStart, prefs.indent > 0).text)
            }) { drawIntoCanvas { rows.draw(it.nativeCanvas, ink.toArgb(), extra) } }
        }
    }
    ReaderFooter(model, ink, prefs.horizontalMargin, continuous = false,
        position = visible.start, end = if (ready) visible.end else visible.start, pages = if (countedPage) chapterPages else emptyList())
}

@Composable
private fun DirectoryButton(model: ReaderModel, open: () -> Unit) {
    TextButton(onClick = open, enabled = !model.busy, modifier = Modifier.semantics {
        stateDescription = if (model.indexing) "目录生成中" else "目录可用"
    }) { Text("目录") }
}

private fun fitPage(window: Page, plan: ChineseLayout.Plan, backwards: Boolean, height: Int): Page {
    if (plan.height <= height || plan.rows.isEmpty()) return window
    if (backwards) {
        val first = plan.rows.firstOrNull { plan.height - it.top <= height } ?: plan.rows.last()
        val cut = first.start
        return Page(window.text.substring(cut), window.start + cut, window.end,
            if (cut == 0) window.paragraphStart else window.text[cut - 1] == '\n')
    }
    val last = plan.rows.lastOrNull { it.bottom <= height } ?: plan.rows.first()
    return Page(window.text.substring(0, last.end), window.start, window.start + last.end, window.paragraphStart)
}
