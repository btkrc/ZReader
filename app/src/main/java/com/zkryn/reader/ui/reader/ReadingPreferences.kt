package com.zkryn.reader.ui.reader

import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first

internal enum class TapAction(val label: String) {
    PREVIOUS("上一页"), NEXT("下一页"), SETTINGS("设置"), MENU("阅读菜单"), DIRECTORY("目录"), NONE("无操作")
}

internal data class ReadingPreferences(
    val continuous: Boolean = false,
    val family: Int = 0,
    val size: Int = 22,
    val tracking: Int = 0,
    val lineGap: Int = 8,
    val paragraphGap: Int = 0,
    val horizontalMargin: Int = 8,
    val verticalMargin: Int = 8,
    val indent: Int = 2,
    val zones: List<TapAction> = listOf(
        TapAction.PREVIOUS, TapAction.NONE, TapAction.NEXT,
        TapAction.PREVIOUS, TapAction.MENU, TapAction.NEXT,
        TapAction.PREVIOUS, TapAction.NONE, TapAction.NEXT
    ),
    val backgroundRgb: Int? = null,
    val textRgb: Int? = null,
    val volumePages: Boolean = false,
    val keepScreenOn: Boolean = true
) {
    fun area(x: Float, y: Float): TapAction =
        zones[(y * 3).toInt().coerceIn(0, 2) * 3 + (x * 3).toInt().coerceIn(0, 2)]
}

internal val fontNames = listOf("系统默认", "无衬线", "衬线", "等宽")
private val Context.readingStore by preferencesDataStore("reading")
private val mode = booleanPreferencesKey("continuous")
private val typesetting = stringPreferencesKey("typesetting")
private val zonesKey = stringPreferencesKey("zones")
private val zonesCustomized = booleanPreferencesKey("zones_customized")
private val eyeKey = booleanPreferencesKey("eye_comfort")
private val backgroundKey = intPreferencesKey("background_rgb")
private val textKey = intPreferencesKey("text_rgb")
private val volumeKey = booleanPreferencesKey("volume_pages")
private val keepScreenOnKey = booleanPreferencesKey("keep_screen_on")

internal fun Context.readingPreferences() = readingStore.data.map { data ->
    val defaults = ReadingPreferences()
    val values = data[typesetting]?.split(',')?.map { it.toIntOrNull() }.orEmpty()
    fun value(index: Int, default: Int, range: IntRange) =
        values.getOrNull(index)?.takeIf { it in range } ?: default
    val zones = data[zonesKey]?.split(',')?.mapNotNull { name -> TapAction.entries.find { it.name == name } }
    ReadingPreferences(data[mode] ?: defaults.continuous,
        value(0, defaults.family, fontNames.indices), value(1, defaults.size, 14..36),
        value(2, defaults.tracking, 0..6), value(3, defaults.lineGap, 0..24),
        value(4, defaults.paragraphGap, 0..24), value(5, defaults.horizontalMargin, 0..40),
        value(6, defaults.verticalMargin, 0..32), value(7, defaults.indent, 0..4),
        zones?.takeIf { it.size == 9 }?.let {
            if (data[zonesCustomized] != true && it == defaults.zones.toMutableList().apply { this[4] = TapAction.SETTINGS }) {
                defaults.zones
            } else it
        } ?: defaults.zones,
        data[backgroundKey], data[textKey], data[volumeKey] ?: false, data[keepScreenOnKey] ?: defaults.keepScreenOn)
}

internal suspend fun Context.saveReadingPreferences(value: ReadingPreferences) {
    readingStore.edit { data ->
        data[mode] = value.continuous
        data[typesetting] = listOf(value.family, value.size, value.tracking, value.lineGap,
            value.paragraphGap, value.horizontalMargin, value.verticalMargin, value.indent).joinToString(",")
        data[zonesKey] = value.zones.joinToString(",") { it.name }
        data[zonesCustomized] = true
        data.remove(eyeKey)
        data[volumeKey] = value.volumePages
        data[keepScreenOnKey] = value.keepScreenOn
        if (value.backgroundRgb == null) data.remove(backgroundKey) else data[backgroundKey] = value.backgroundRgb
        if (value.textRgb == null) data.remove(textKey) else data[textKey] = value.textRgb
    }
}

private val chapterRulesKey = stringSetPreferencesKey("chapter_rules")

internal suspend fun Context.globalChapterRules(): List<String> =
    readingStore.data.first()[chapterRulesKey].orEmpty().sorted()

internal suspend fun Context.storeChapterRule(rule: String) {
    readingStore.edit { data ->
        val rules = data[chapterRulesKey].orEmpty() + rule
        require(rules.size <= 32) { "全局规则库最多保存 32 条" }
        data[chapterRulesKey] = rules
    }
}
