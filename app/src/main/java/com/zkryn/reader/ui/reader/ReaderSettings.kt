/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.zkryn.reader.R
import com.zkryn.reader.reader.TxtDocument
import com.zkryn.reader.ui.SettingWithSeparator
import com.zkryn.reader.ui.theme.LocalNightTheme

@Composable
internal fun ReaderSettings(model: ReaderModel, prefs: ReadingPreferences, openRules: () -> Unit, close: () -> Unit) {
    val keepScreenOnLabel = stringResource(R.string.keep_screen_on)
    BackHandler(onBack = close)
    DisposableEffect(model) {
        model.beginSettings()
        onDispose { model.endSettings() }
    }
    var zonesExpanded by rememberSaveable { mutableStateOf(false) }
    Surface(Modifier.fillMaxSize().testTag("reader-settings-page")) {
        Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = close) { Text(stringResource(R.string.close)) }
                Text(stringResource(R.string.reader_settings), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            }
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp)) {
                SettingsHeading(stringResource(R.string.reading_mode))
                SettingWithSeparator {
                    TextButton(onClick = { model.updatePreferences(prefs.copy(continuous = !prefs.continuous)) }) {
                        Text(if (prefs.continuous) stringResource(R.string.scroll_mode) else stringResource(R.string.paged_mode))
                    }
                }
                if (!prefs.continuous) {
                    SettingWithSeparator {
                        PreferenceMenu(stringResource(R.string.page_animation, stringResource(prefs.pageTurnAnimation.label)), PageTurnAnimation.entries.map { stringResource(it.label) }) {
                            model.updatePreferences(prefs.copy(pageTurnAnimation = PageTurnAnimation.entries[it]))
                        }
                    }
                }
                SettingWithSeparator {
                    ListItem(headlineContent = { Text(stringResource(R.string.volume_pages)) }, trailingContent = {
                        Switch(prefs.volumePages, { model.updatePreferences(prefs.copy(volumePages = it)) })
                    })
                }
                SettingWithSeparator {
                    ListItem(headlineContent = { Text(stringResource(R.string.keep_screen_on)) }, trailingContent = {
                        Switch(prefs.keepScreenOn, { model.updatePreferences(prefs.copy(keepScreenOn = it)) },
                            modifier = Modifier.semantics { contentDescription = keepScreenOnLabel })
                    })
                }
                SettingsHeading(stringResource(R.string.tap_actions))
                SettingWithSeparator(divide = !model.isEpub) {
                    Column {
                        TextButton(onClick = { zonesExpanded = !zonesExpanded }) { Text(stringResource(R.string.tap_zones)) }
                        if (zonesExpanded) repeat(3) { row ->
                            Row {
                                repeat(3) { column ->
                                    val index = row * 3 + column
                                    PreferenceMenu(stringResource(prefs.zones[index].label), TapAction.entries.map { stringResource(it.label) },
                                        Modifier.weight(1f).testTag("tap-zone-$index")) { choice ->
                                        val zones = prefs.zones.toMutableList().apply { this[index] = TapAction.entries[choice] }
                                        model.updatePreferences(prefs.copy(zones = zones))
                                    }
                                }
                            }
                        }
                    }
                }
                if (!model.isEpub) {
                    SettingsHeading(stringResource(R.string.txt_parsing))
                    val encoding = model.choice.ifEmpty { "自动" }
                    val auto = stringResource(R.string.auto_encoding)
                    SettingWithSeparator {
                        Column {
                            PreferenceMenu(stringResource(R.string.encoding_display, if (encoding == "自动") auto else encoding),
                                TxtDocument.encodings.map { if (it == "自动") auto else it }) { model.changeEncoding(TxtDocument.encodings[it]) }
                            Text(stringResource(R.string.detected_encoding, model.detected.ifEmpty { stringResource(R.string.detecting) }), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    TextButton(onClick = openRules) { Text(stringResource(R.string.chapter_rules)) }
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
internal fun ReaderQuickSettings(model: ReaderModel, prefs: ReadingPreferences, section: Int, close: () -> Unit) {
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
                Text(stringResource(section), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                if (section == R.string.layout) {
                    TextButton(onClick = { confirmReset = true }) { Text(stringResource(R.string.reset_defaults)) }
                }
                TextButton(onClick = close) { Text(stringResource(R.string.close)) }
            }
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (section == R.string.layout) {
                    PreferenceMenu(stringResource(R.string.font_display, stringResource(fontNames[draft.family])),
                        fontNames.map { stringResource(it) }) { update(draft.copy(family = it)) }
                    PreferenceSlider(R.string.font_size, draft.size, 14..36, model::flushPreferencePreview) { update(draft.copy(size = it), true) }
                    PreferenceSlider(R.string.letter_spacing, draft.tracking, 0..6, model::flushPreferencePreview) { update(draft.copy(tracking = it), true) }
                    PreferenceSlider(R.string.line_spacing, draft.lineGap, 0..24, model::flushPreferencePreview) { update(draft.copy(lineGap = it), true) }
                    PreferenceSlider(R.string.paragraph_spacing, draft.paragraphGap, 0..24, model::flushPreferencePreview) { update(draft.copy(paragraphGap = it), true) }
                    PreferenceSlider(R.string.side_margins, draft.horizontalMargin, 0..40, model::flushPreferencePreview) { update(draft.copy(horizontalMargin = it), true) }
                    PreferenceSlider(R.string.top_margin, draft.topMargin, 0..32, model::flushPreferencePreview) { update(draft.copy(topMargin = it), true) }
                    PreferenceSlider(R.string.bottom_margin, draft.bottomMargin, 0..32, model::flushPreferencePreview) { update(draft.copy(bottomMargin = it), true) }
                    PreferenceSlider(R.string.first_line_indent, draft.indent, 0..4, model::flushPreferencePreview) { update(draft.copy(indent = it), true) }
                } else {
                    val night = LocalNightTheme.current
                    key(night) { ReaderColors(draft, night) { update(it) } }
                }
            }
        }
        if (confirmReset) {
            AlertDialog(
                onDismissRequest = { confirmReset = false },
                title = { Text(stringResource(R.string.reset_layout_title)) },
                text = { Text(stringResource(R.string.reset_layout_prompt)) },
                confirmButton = {
                    TextButton(onClick = {
                        val defaults = ReadingPreferences()
                        update(draft.copy(family = defaults.family, size = defaults.size, tracking = defaults.tracking,
                            lineGap = defaults.lineGap, paragraphGap = defaults.paragraphGap,
                            horizontalMargin = defaults.horizontalMargin, topMargin = defaults.topMargin, bottomMargin = defaults.bottomMargin,
                            indent = defaults.indent))
                        confirmReset = false
                    }) { Text(stringResource(R.string.reset)) }
                },
                dismissButton = { TextButton(onClick = { confirmReset = false }) { Text(stringResource(R.string.cancel)) } }
            )
        }
    }
}

@Composable
private fun ReaderColors(prefs: ReadingPreferences, night: Boolean, change: (ReadingPreferences) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val currentBackground = if (night) prefs.nightBackgroundRgb else prefs.backgroundRgb
    val currentText = if (night) prefs.nightTextRgb else prefs.textRgb
    fun update(background: Int?, text: Int?) {
        change(if (night) prefs.copy(nightBackgroundRgb = background, nightTextRgb = text)
            else prefs.copy(backgroundRgb = background, textRgb = text))
    }
    val palettes = listOf(
        Triple(stringResource(R.string.theme_colors), null, null),
        Triple(stringResource(R.string.light_paper), 0xddc090, 0x3e3422),
        Triple(stringResource(R.string.dark_gray), 0x202124, 0xe4e2df)
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((name, background, text) in palettes) {
            val selected = currentBackground == background && currentText == text
            Surface(Modifier.weight(1f).selectable(selected, role = Role.RadioButton,
                onClick = { update(background, text) }),
                shape = MaterialTheme.shapes.medium, color = background?.opaqueColor() ?: colors.surface,
                contentColor = text?.opaqueColor() ?: colors.onSurface,
                border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) colors.primary else colors.outline)) {
                Box(Modifier.heightIn(min = 48.dp).padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
                    Text(name, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
    ColorField(stringResource(R.string.background_color), currentBackground) { update(it, currentText) }
    ColorField(stringResource(R.string.text_color), currentText) { update(currentBackground, it) }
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
    }, label = { Text(label) }, placeholder = { Text(stringResource(R.string.hex_hint)) }, singleLine = true,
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
private fun PreferenceSlider(labelId: Int, value: Int, range: IntRange, finish: () -> Unit, change: (Int) -> Unit) {
    val label = stringResource(labelId)
    Text(stringResource(R.string.slider_value, label, value), style = MaterialTheme.typography.labelLarge)
    Slider(value.toFloat(), { change(kotlin.math.round(it).toInt()) },
        valueRange = range.first.toFloat()..range.last.toFloat(), steps = range.last - range.first - 1,
        onValueChangeFinished = finish, modifier = Modifier.testTag(label).semantics { contentDescription = label })
}

private fun Int.opaqueColor() = Color(this or (0xff shl 24))
private fun Int?.rgbInput(): String = this?.let { "#" + it.toString(16).padStart(6, '0').uppercase() }.orEmpty()
private fun String.parseRgb(): Int? = trim().removePrefix("#").takeIf { it.length == 6 && it.all { digit ->
    digit in '0'..'9' || digit.lowercaseChar() in 'a'..'f'
} }?.toIntOrNull(16)
