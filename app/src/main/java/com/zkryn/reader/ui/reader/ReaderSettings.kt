package com.zkryn.reader.ui.reader

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.zkryn.reader.reader.TxtDocument

@Composable
internal fun ReaderSettings(model: ReaderModel, prefs: ReadingPreferences, openRules: () -> Unit, close: () -> Unit) {
    BackHandler(onBack = close)
    DisposableEffect(model) {
        model.beginSettings()
        onDispose { model.endSettings() }
    }
    var zonesExpanded by rememberSaveable { mutableStateOf(false) }
    Surface(Modifier.fillMaxSize().testTag("reader-settings-page")) {
        Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = close) { Text("关闭") }
                Text("阅读设置", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            }
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp)) {
                SettingsHeading("阅读方式")
                TextButton(onClick = { model.updatePreferences(prefs.copy(continuous = !prefs.continuous)) }) {
                    Text(if (prefs.continuous) "阅读方式：连续滚动" else "阅读方式：点击翻页")
                }
                ListItem(headlineContent = { Text("音量键翻页") }, trailingContent = {
                    Switch(prefs.volumePages, { model.updatePreferences(prefs.copy(volumePages = it)) })
                })
                ListItem(headlineContent = { Text("阅读时保持屏幕常亮") }, trailingContent = {
                    Switch(prefs.keepScreenOn, { model.updatePreferences(prefs.copy(keepScreenOn = it)) },
                        modifier = Modifier.semantics { contentDescription = "阅读时保持屏幕常亮" })
                })
                SettingsHeading("点击操作")
                TextButton(onClick = { zonesExpanded = !zonesExpanded }) { Text("九宫格点击区域") }
                if (zonesExpanded) repeat(3) { row ->
                    Row {
                        repeat(3) { column ->
                            val index = row * 3 + column
                            PreferenceMenu(prefs.zones[index].label, TapAction.entries.map { it.label },
                                Modifier.weight(1f).testTag("tap-zone-$index")) { choice ->
                                val zones = prefs.zones.toMutableList().apply { this[index] = TapAction.entries[choice] }
                                model.updatePreferences(prefs.copy(zones = zones))
                            }
                        }
                    }
                }
                if (!model.isEpub) {
                    SettingsHeading("TXT 解析")
                    val encoding = model.choice.ifEmpty { "自动" }
                    PreferenceMenu("编码 · $encoding", TxtDocument.encodings) { model.changeEncoding(TxtDocument.encodings[it]) }
                    Text("当前解码：" + model.detected.ifEmpty { "待识别" }, style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = openRules) { Text("章节识别") }
                }
            }
        }
    }
}

@Composable
private fun SettingsHeading(title: String) {
    Text(title, Modifier.padding(top = 12.dp, bottom = 6.dp), color = MaterialTheme.colorScheme.primary,
        style = MaterialTheme.typography.titleSmall)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaderQuickSettings(model: ReaderModel, prefs: ReadingPreferences, section: String, close: () -> Unit) {
    var draft by remember { mutableStateOf(prefs) }
    var confirmReset by rememberSaveable { mutableStateOf(false) }
    DisposableEffect(model) {
        model.beginSettings()
        onDispose { model.endSettings() }
    }
    fun update(value: ReadingPreferences, throttled: Boolean = false) {
        draft = value
        model.updatePreferences(value, throttled)
    }
    val panelHeight = (LocalConfiguration.current.screenHeightDp * .54f).dp
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        scrimColor = Color.Transparent) {
        Column(Modifier.fillMaxWidth().heightIn(max = panelHeight).padding(horizontal = 20.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(section, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                if (section == "排版") {
                    TextButton(onClick = { confirmReset = true }) { Text("恢复默认") }
                }
                TextButton(onClick = close) { Text("关闭") }
            }
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (section == "排版") {
                    PreferenceMenu("字体 · " + fontNames[draft.family], fontNames) { update(draft.copy(family = it)) }
                    PreferenceSlider("字号", draft.size, 14..36, model::flushPreferencePreview) { update(draft.copy(size = it), true) }
                    PreferenceSlider("字距", draft.tracking, 0..6, model::flushPreferencePreview) { update(draft.copy(tracking = it), true) }
                    PreferenceSlider("附加行距", draft.lineGap, 0..24, model::flushPreferencePreview) { update(draft.copy(lineGap = it), true) }
                    PreferenceSlider("段距", draft.paragraphGap, 0..24, model::flushPreferencePreview) { update(draft.copy(paragraphGap = it), true) }
                    PreferenceSlider("左右边距", draft.horizontalMargin, 0..40, model::flushPreferencePreview) { update(draft.copy(horizontalMargin = it), true) }
                    PreferenceSlider("上下边距", draft.verticalMargin, 0..32, model::flushPreferencePreview) { update(draft.copy(verticalMargin = it), true) }
                    PreferenceSlider("首行缩进（字）", draft.indent, 0..4, model::flushPreferencePreview) { update(draft.copy(indent = it), true) }
                } else {
                    ReaderColors(draft) { update(it) }
                }
            }
        }
        if (confirmReset) {
            AlertDialog(
                onDismissRequest = { confirmReset = false },
                title = { Text("恢复默认排版？") },
                text = { Text("将字体、字号、字距、行距、段距、边距和首行缩进恢复为默认值。") },
                confirmButton = {
                    TextButton(onClick = {
                        val defaults = ReadingPreferences()
                        update(draft.copy(family = defaults.family, size = defaults.size, tracking = defaults.tracking,
                            lineGap = defaults.lineGap, paragraphGap = defaults.paragraphGap,
                            horizontalMargin = defaults.horizontalMargin, verticalMargin = defaults.verticalMargin,
                            indent = defaults.indent))
                        confirmReset = false
                    }) { Text("恢复") }
                },
                dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("取消") } }
            )
        }
    }
}

@Composable
private fun ReaderColors(prefs: ReadingPreferences, change: (ReadingPreferences) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val palettes = listOf(
        Triple("跟随主题", null, null),
        Triple("浅纸", 0xddc090, 0x3e3422),
        Triple("深灰", 0x202124, 0xe4e2df)
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((name, background, text) in palettes) {
            val selected = prefs.backgroundRgb == background && prefs.textRgb == text
            Surface(Modifier.weight(1f).selectable(selected, role = Role.RadioButton,
                onClick = { change(prefs.copy(backgroundRgb = background, textRgb = text)) }),
                shape = MaterialTheme.shapes.medium, color = background?.opaqueColor() ?: colors.surface,
                contentColor = text?.opaqueColor() ?: colors.onSurface,
                border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) colors.primary else colors.outline)) {
                Box(Modifier.heightIn(min = 48.dp).padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
                    Text(name, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
    ColorField("背景颜色", prefs.backgroundRgb) { change(prefs.copy(backgroundRgb = it)) }
    ColorField("文字颜色", prefs.textRgb) { change(prefs.copy(textRgb = it)) }
}

@Composable
private fun ColorField(label: String, value: Int?, change: (Int?) -> Unit) {
    var input by rememberSaveable { mutableStateOf(value.rgbInput()) }
    LaunchedEffect(value) {
        if (input.parseRgb() != value) input = value.rgbInput()
    }
    OutlinedTextField(input, {
        input = it
        val rgb = it.parseRgb()
        if (it.isBlank() || rgb != null) change(rgb)
    }, label = { Text(label) }, placeholder = { Text("#RRGGBB") }, singleLine = true,
        isError = input.isNotBlank() && input.parseRgb() == null, modifier = Modifier.fillMaxWidth())
}

@Composable
private fun PreferenceMenu(label: String, values: List<String>, modifier: Modifier = Modifier, select: (Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier) {
        TextButton(onClick = { expanded = true }) { Text(label) }
        DropdownMenu(expanded, { expanded = false }) {
            values.forEachIndexed { index, value ->
                DropdownMenuItem({ Text(value) }, { select(index); expanded = false },
                    modifier = Modifier.testTag("preference-option-$index"))
            }
        }
    }
}

@Composable
private fun PreferenceSlider(label: String, value: Int, range: IntRange, finish: () -> Unit, change: (Int) -> Unit) {
    Text("$label　$value", style = MaterialTheme.typography.labelLarge)
    Slider(value.toFloat(), { change(kotlin.math.round(it).toInt()) },
        valueRange = range.first.toFloat()..range.last.toFloat(), steps = range.last - range.first - 1,
        onValueChangeFinished = finish, modifier = Modifier.testTag(label).semantics { contentDescription = label })
}

private fun Int.opaqueColor() = Color(this or (0xff shl 24))
private fun Int?.rgbInput(): String = this?.let { "#" + it.toString(16).padStart(6, '0').uppercase() }.orEmpty()
private fun String.parseRgb(): Int? = trim().removePrefix("#").takeIf { it.length == 6 && it.all { digit ->
    digit in '0'..'9' || digit.lowercaseChar() in 'a'..'f'
} }?.toIntOrNull(16)
