package com.zkryn.reader.ui.reader

import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import android.os.Bundle
import android.view.KeyEvent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.delay
import androidx.compose.ui.semantics.text
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.platform.testTag
import kotlin.math.abs
import androidx.activity.compose.BackHandler
import androidx.compose.ui.semantics.onClick
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zkryn.reader.reader.Page
import com.zkryn.reader.reader.Chapter
import com.zkryn.reader.reader.headingRanges
import com.zkryn.reader.reader.TxtDocument
import com.zkryn.reader.ui.theme.ZReaderTheme

internal val PageRowsKey = SemanticsPropertyKey<List<ChineseLayout.Row>>("ReadingRows")
internal val PageLineGapKey = SemanticsPropertyKey<Float>("ReadingPageExtraGap")
internal val ReadingRangeKey = SemanticsPropertyKey<LongRange>("ReadingSourceRange")
private var SemanticsPropertyReceiver.readingRange by ReadingRangeKey

class ReaderActivity : ComponentActivity() {
    private val model: ReaderModel by viewModels()
    private var volumeTurn: ((Boolean) -> Unit)? = null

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

    override fun onPause() {
        model.saveScroll()
        super.onPause()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent.getStringExtra("bookUri") ?: return finish()
        enableEdgeToEdge()
        model.open(uri)
        setContent { ZReaderTheme { ReaderScreen(model, ::finish) { volumeTurn = it } } }
    }
}

@Composable
private fun ReaderScreen(model: ReaderModel, back: () -> Unit, setVolume: (((Boolean) -> Unit)?) -> Unit) {
    var dialog by rememberSaveable { mutableStateOf("") }
    var menu by rememberSaveable { mutableStateOf(false) }
    BackHandler(menu) { menu = false }
    val prefs = model.preferences
    val continuous = prefs.continuous
    val page = model.page
    var previousEnd by remember(model.settingsLayoutRevision) { mutableLongStateOf(-1L) }
    val palette = MaterialTheme.colorScheme
    val paper = prefs.backgroundRgb?.let { Color(it or (0xff shl 24)) }
        ?: if (prefs.eyeComfort) Color(0xffe7eddb) else palette.surface
    val ink = prefs.textRgb?.let { Color(it or (0xff shl 24)) }
        ?: if (prefs.eyeComfort) Color(0xff263329) else palette.onSurface
    var continuousView by remember { mutableStateOf<ContinuousText?>(null) }
    var pagedTurn by remember { mutableStateOf<((Boolean) -> Unit)?>(null) }
    val currentTurn by rememberUpdatedState(pagedTurn)
    SideEffect {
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
    Scaffold(containerColor = paper, contentWindowInsets = WindowInsets.safeDrawing) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            Column(Modifier.fillMaxSize()) {
                if (page == null) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        if (!model.busy) TextButton(onClick = { model.rebuild(null, null) }) { Text("重新读取") }
                    }
                } else {
                    val pageHistory = remember(prefs) { linkedMapOf<Long, Long>() }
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
            if (menu) {
                Box(Modifier.matchParentSize().clickable(onClickLabel = "关闭阅读菜单") { menu = false })
                Surface(Modifier.align(Alignment.TopCenter).fillMaxWidth(), color = palette.surface) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = back) { Text("返回") }
                        Text(model.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        TextButton(onClick = { menu = false; dialog = "设置" }, enabled = !model.busy) { Text("设置") }
                        TextButton(onClick = { menu = false; dialog = "阅读工具" }, enabled = !model.busy && page != null) { Text("更多") }
                    }
                }
                Surface(Modifier.align(Alignment.BottomCenter).fillMaxWidth(), color = palette.surface) {
                    Row(horizontalArrangement = Arrangement.SpaceEvenly) {
                        if (!continuous) TextButton(onClick = { menu = false; pagedTurn?.invoke(false) }) { Text("上一页") }
                        DirectoryButton(model) { menu = false; dialog = "目录" }
                        if (!continuous) TextButton(onClick = { menu = false; pagedTurn?.invoke(true) }) { Text("下一页") }
                    }
                }
            }
            if (showLoading && model.foregroundLoading) {
                LinearProgressIndicator(Modifier.align(Alignment.TopCenter).fillMaxWidth().testTag("reader-loading"),
                    color = MaterialTheme.colorScheme.primary)
            }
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
            if (model.chapters.isNotEmpty()) LazyColumn {
                items(model.chapters, key = { it.offset }) { chapter ->
                    Text(chapter.title, Modifier.fillMaxWidth().clickable {
                        previousEnd = -1
                        model.turn(chapter.offset, indicateLoading = true)
                        dialog = ""
                    }.padding(vertical = 12.dp))
                }
            }
            }
        }, confirmButton = { TextButton(onClick = { dialog = "" }) { Text("关闭") } },
            dismissButton = { if (!model.isEpub) TextButton(onClick = { dialog = "章节识别" }) { Text("章节识别") } })
        "章节识别" -> ChapterRulesDialog(model) { dialog = "目录" }
        "设置" -> ReaderSettings(model, prefs) { dialog = "" }
        "阅读工具", "进度", "搜索", "书签" -> ReaderTools(model, dialog, { dialog = it }, { offset ->
            val fromEnd = !continuous && offset >= model.length
            previousEnd = if (fromEnd) model.length else -1
            model.turn(offset, backwards = fromEnd, indicateLoading = true)
            dialog = ""
        }) { dialog = "" }
    }
}

@Composable
private fun ColumnScope.PagedText(
    model: ReaderModel, page: com.zkryn.reader.reader.Page, prefs: ReadingPreferences,
    history: MutableMap<Long, Long>, previousEnd: Long, setPreviousEnd: (Long) -> Unit,
    ink: Color, setVolumeTurn: ((Boolean) -> Unit) -> Unit, openMenu: () -> Unit, openDialog: (String) -> Unit
) {
    val density = LocalDensity.current
    val layoutPrefs = prefs.copy(zones = emptyList(), eyeComfort = false, backgroundRgb = null, textRgb = null, volumePages = false)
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

@Composable
private fun ReaderSettings(model: ReaderModel, prefs: ReadingPreferences, close: () -> Unit) {
    var draft by remember { mutableStateOf(prefs) }
    var encoding by rememberSaveable { mutableStateOf(model.choice) }
    var showZones by remember { mutableStateOf(false) }
    var background by remember { mutableStateOf(prefs.backgroundRgb.rgbInput()) }
    var textColor by remember { mutableStateOf(prefs.textRgb.rgbInput()) }
    DisposableEffect(model) {
        model.beginSettings()
        onDispose { model.endSettings() }
    }
    fun update(value: ReadingPreferences, throttled: Boolean = false) {
        draft = value
        model.updatePreferences(value, throttled)
    }
    AlertDialog(onDismissRequest = close, title = { Text("阅读设置") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            TextButton(onClick = { update(draft.copy(continuous = !draft.continuous)) }) {
                Text(if (draft.continuous) "阅读方式：连续滚动" else "阅读方式：点击翻页")
            }
            TextButton(onClick = { showZones = !showZones }) { Text("九宫格点击区域") }
            if (showZones) repeat(3) { row ->
                Row {
                    repeat(3) { column ->
                        val index = row * 3 + column
                        PreferenceMenu(draft.zones[index].label, TapAction.entries.map { it.label }, Modifier.weight(1f).testTag("tap-zone-$index")) {
                            update(draft.copy(zones = draft.zones.toMutableList().apply { this[index] = TapAction.entries[it] }))
                        }
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("护眼模式", Modifier.weight(1f))
                Switch(draft.eyeComfort, { update(draft.copy(eyeComfort = it)) })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("音量键翻页", Modifier.weight(1f))
                Switch(draft.volumePages, { update(draft.copy(volumePages = it)) })
            }
            OutlinedTextField(background, {
                background = it
                val color = it.parseRgb()
                if (it.isBlank() || color != null) update(draft.copy(backgroundRgb = color))
            }, label = { Text("背景颜色（十六进制）") },
                placeholder = { Text("例如 #F5ECD9") }, singleLine = true,
                isError = background.isNotBlank() && background.parseRgb() == null)
            OutlinedTextField(textColor, {
                textColor = it
                val color = it.parseRgb()
                if (it.isBlank() || color != null) update(draft.copy(textRgb = color))
            }, label = { Text("文字颜色（十六进制）") },
                placeholder = { Text("例如 #202020") }, singleLine = true,
                isError = textColor.isNotBlank() && textColor.parseRgb() == null)
            PreferenceMenu("字体 · " + fontNames[draft.family], fontNames) { update(draft.copy(family = it)) }
            PreferenceSlider("字号", draft.size, 14..36, model::flushPreferencePreview) { update(draft.copy(size = it), throttled = true) }
            PreferenceSlider("字距", draft.tracking, 0..6, model::flushPreferencePreview) { update(draft.copy(tracking = it), throttled = true) }
            PreferenceSlider("附加行距", draft.lineGap, 0..24, model::flushPreferencePreview) { update(draft.copy(lineGap = it), throttled = true) }
            PreferenceSlider("段距", draft.paragraphGap, 0..24, model::flushPreferencePreview) { update(draft.copy(paragraphGap = it), throttled = true) }
            PreferenceSlider("左右边距", draft.horizontalMargin, 0..40, model::flushPreferencePreview) { update(draft.copy(horizontalMargin = it), throttled = true) }
            PreferenceSlider("上下边距", draft.verticalMargin, 0..32, model::flushPreferencePreview) { update(draft.copy(verticalMargin = it), throttled = true) }
            PreferenceSlider("首行缩进（字）", draft.indent, 0..4, model::flushPreferencePreview) { update(draft.copy(indent = it), throttled = true) }
            if (!model.isEpub) {
                PreferenceMenu("编码 · " + encoding, TxtDocument.encodings) {
                    encoding = TxtDocument.encodings[it]
                    model.changeEncoding(encoding)
                }
                Text("当前解码：" + model.detected.ifEmpty { "待识别" })
            }
        }
    }, confirmButton = { TextButton(onClick = close) { Text("关闭") } })
}

@Composable
private fun PreferenceMenu(label: String, values: List<String>, modifier: Modifier = Modifier, select: (Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier) {
        TextButton(onClick = { expanded = true }) { Text(label) }
        DropdownMenu(expanded, { expanded = false }) {
            values.forEachIndexed { index, value ->
                DropdownMenuItem({ Text(value) }, { select(index); expanded = false }, modifier = Modifier.testTag("preference-option-$index"))
            }
        }
    }
}

@Composable
private fun PreferenceSlider(label: String, value: Int, range: IntRange, finish: () -> Unit, change: (Int) -> Unit) {
    Text("$label　$value")
    Slider(value.toFloat(), { change(kotlin.math.round(it).toInt()) },
        valueRange = range.first.toFloat()..range.last.toFloat(), steps = range.last - range.first - 1,
        onValueChangeFinished = finish,
        modifier = Modifier.testTag(label))
}

private fun Int?.rgbInput(): String = this?.let { "#" + it.toString(16).padStart(6, '0').uppercase() }.orEmpty()
private fun String.parseRgb(): Int? = trim().removePrefix("#").takeIf { it.length == 6 && it.all { digit ->
    digit in '0'..'9' || digit.lowercaseChar() in 'a'..'f'
} }?.toIntOrNull(16)
