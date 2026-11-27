package com.zkryn.reader.ui.reader

import android.os.Bundle
import android.view.KeyEvent
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.delay
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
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
    var previousEnd by remember { mutableLongStateOf(-1L) }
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
    Scaffold(containerColor = paper) { padding ->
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
                            update = { it.configure(prefs, ink.toArgb(), model.length, model.chapters) },
                            modifier = Modifier.weight(1f).fillMaxWidth()
                        )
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
            dismissButton = { TextButton(onClick = { dialog = "章节识别" }) { Text("章节识别") } })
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
    val measure = rememberTextMeasurer()
    val style = LocalTextStyle.current.copy(
        fontSize = prefs.size.sp,
        letterSpacing = prefs.tracking.sp,
        fontFamily = listOf(null, FontFamily.SansSerif, FontFamily.Serif, FontFamily.Monospace)[prefs.family],
        lineHeight = (prefs.size + prefs.lineGap + 4).sp,
        lineBreak = LineBreak.Simple.copy(strictness = LineBreak.Strictness.Strict),
        platformStyle = PlatformTextStyle(includeFontPadding = true)
    )
    var extent by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    val backwards = previousEnd == page.end
    val edge = if (backwards) page.end else page.start
    var window by remember(page, backwards) { mutableStateOf(page) }
    var requested by remember(page, backwards) { mutableIntStateOf(page.text.length.coerceAtLeast(360)) }
    val windowHeadings = remember(window, model.chapters) { headingRanges(model.chapters, window.start, window.text.length) }
    val visible = remember(window, backwards, extent, style, measure, prefs.indent, prefs.paragraphGap, windowHeadings) {
        if (extent.width <= 0 || extent.height <= 0 || window.text.isEmpty()) window
        else fitPage(window, backwards, extent, prefs, style, measure, model.chapters)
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
        if (ready) Text(formatBody(if (visible.text.isEmpty()) "文件为空" else visible.text.trimEndSingleBreak(),
            prefs, !visible.paragraphStart, headingRanges(model.chapters, visible.start, visible.text.trimEndSingleBreak().length)).text,
            style = style, color = ink)
    }
}

@Composable
private fun DirectoryButton(model: ReaderModel, open: () -> Unit) {
    TextButton(onClick = open, enabled = !model.busy, modifier = Modifier.semantics {
        stateDescription = if (model.indexing) "目录生成中" else "目录可用"
    }) { Text("目录") }
}

private fun fitPage(
    window: Page, backwards: Boolean, extent: androidx.compose.ui.unit.IntSize,
    prefs: ReadingPreferences, style: androidx.compose.ui.text.TextStyle,
    measure: androidx.compose.ui.text.TextMeasurer, chapters: List<Chapter>
): Page {
    val raw = window.text
    val width = Constraints(maxWidth = extent.width)
    val formatted = formatBody(raw, prefs, !window.paragraphStart, headingRanges(chapters, window.start, raw.length))
    val layout = measure.measure(formatted.text, style, constraints = width)
    if (layout.size.height <= extent.height) return window

    // 先按完整窗口的行边界选择候选，再校验单独绘制时的字体留白和换行。
    val lineEnds = (0 until layout.lineCount).map { line ->
        if (backwards) formatted.offset(layout.getLineStart(line))
        else formatted.offset(layout.getLineEnd(line))
    }.distinct().filter { if (backwards) it < raw.length else it > 0 }
    val boundaries = lineEnds.filter { keepsPunctuationTogether(raw, it) }.ifEmpty { lineEnds }
    if (boundaries.isEmpty()) return window
    var low = 0
    var high = boundaries.lastIndex
    var best = if (backwards) boundaries.last() else boundaries.first()
    while (low <= high) {
        val middle = (low + high) / 2
        val boundary = boundaries[middle]
        val text = if (backwards) raw.substring(boundary) else raw.substring(0, boundary)
        val paragraphStart = if (!backwards || boundary == 0) window.paragraphStart else raw[boundary - 1] == '\n'
        val trimmed = text.trimEndSingleBreak()
        val start = window.start + if (backwards) boundary else 0
        val fits = measure.measure(formatBody(trimmed, prefs, !paragraphStart,
            headingRanges(chapters, start, trimmed.length)).text,
            style, constraints = width).size.height <= extent.height
        if (fits) best = boundary
        if (fits == backwards) high = middle - 1 else low = middle + 1
    }
    return if (backwards) Page(raw.substring(best), window.start + best, window.end,
        if (best == 0) window.paragraphStart else raw[best - 1] == '\n')
    else window.copy(text = raw.substring(0, best), end = window.start + best)
}

private fun String.trimEndSingleBreak(): String = removeSuffix("\n")



@Composable
private fun ReaderSettings(model: ReaderModel, prefs: ReadingPreferences, close: () -> Unit) {
    var draft by remember { mutableStateOf(prefs) }
    var encoding by rememberSaveable { mutableStateOf(model.choice) }
    var showZones by remember { mutableStateOf(false) }
    var background by remember { mutableStateOf(prefs.backgroundRgb.rgbInput()) }
    var textColor by remember { mutableStateOf(prefs.textRgb.rgbInput()) }
    val colorsValid = (background.isBlank() || background.parseRgb() != null) &&
        (textColor.isBlank() || textColor.parseRgb() != null)
    AlertDialog(onDismissRequest = close, title = { Text("阅读设置") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            TextButton(onClick = { draft = draft.copy(continuous = !draft.continuous) }) {
                Text(if (draft.continuous) "阅读方式：连续滚动" else "阅读方式：点击翻页")
            }
            TextButton(onClick = { showZones = !showZones }) { Text("九宫格点击区域") }
            if (showZones) repeat(3) { row ->
                Row {
                    repeat(3) { column ->
                        val index = row * 3 + column
                        PreferenceMenu(draft.zones[index].label, TapAction.entries.map { it.label }, Modifier.weight(1f).testTag("tap-zone-$index")) {
                            draft = draft.copy(zones = draft.zones.toMutableList().apply { this[index] = TapAction.entries[it] })
                        }
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("护眼模式", Modifier.weight(1f))
                Switch(draft.eyeComfort, { draft = draft.copy(eyeComfort = it) })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("音量键翻页", Modifier.weight(1f))
                Switch(draft.volumePages, { draft = draft.copy(volumePages = it) })
            }
            OutlinedTextField(background, { background = it }, label = { Text("背景颜色（十六进制）") },
                placeholder = { Text("例如 #F5ECD9") }, singleLine = true,
                isError = background.isNotBlank() && background.parseRgb() == null)
            OutlinedTextField(textColor, { textColor = it }, label = { Text("文字颜色（十六进制）") },
                placeholder = { Text("例如 #202020") }, singleLine = true,
                isError = textColor.isNotBlank() && textColor.parseRgb() == null)
            PreferenceMenu("字体 · " + fontNames[draft.family], fontNames) { draft = draft.copy(family = it) }
            PreferenceSlider("字号", draft.size, 14..36) { draft = draft.copy(size = it) }
            PreferenceSlider("字距", draft.tracking, 0..6) { draft = draft.copy(tracking = it) }
            PreferenceSlider("附加行距", draft.lineGap, 0..24) { draft = draft.copy(lineGap = it) }
            PreferenceSlider("段距", draft.paragraphGap, 0..24) { draft = draft.copy(paragraphGap = it) }
            PreferenceSlider("左右边距", draft.horizontalMargin, 0..40) { draft = draft.copy(horizontalMargin = it) }
            PreferenceSlider("上下边距", draft.verticalMargin, 0..32) { draft = draft.copy(verticalMargin = it) }
            PreferenceSlider("首行缩进（字）", draft.indent, 0..4) { draft = draft.copy(indent = it) }
            PreferenceMenu("编码 · " + encoding, TxtDocument.encodings) { encoding = TxtDocument.encodings[it] }
            Text("当前解码：" + model.detected.ifEmpty { "待识别" })
        }
    }, confirmButton = {
        TextButton(enabled = colorsValid, onClick = {
            model.applyPreferences(draft.copy(backgroundRgb = background.parseRgb(), textRgb = textColor.parseRgb()), encoding, model.rule)
            close()
        }) { Text("应用") }
    }, dismissButton = { TextButton(onClick = close) { Text("取消") } })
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
private fun PreferenceSlider(label: String, value: Int, range: IntRange, change: (Int) -> Unit) {
    Text("$label　$value")
    Slider(value.toFloat(), { change(kotlin.math.round(it).toInt()) },
        valueRange = range.first.toFloat()..range.last.toFloat(), steps = range.last - range.first - 1,
        modifier = Modifier.testTag(label))
}

private fun Int?.rgbInput(): String = this?.let { "#" + it.toString(16).padStart(6, '0').uppercase() }.orEmpty()
private fun String.parseRgb(): Int? = trim().removePrefix("#").takeIf { it.length == 6 && it.all { digit ->
    digit in '0'..'9' || digit.lowercaseChar() in 'a'..'f'
} }?.toIntOrNull(16)
