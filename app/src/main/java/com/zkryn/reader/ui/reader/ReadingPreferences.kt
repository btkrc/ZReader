/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.ui.reader

import android.content.Context
import com.zkryn.reader.backup.coordinatedEdit
import androidx.annotation.StringRes
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import com.zkryn.reader.R
import com.zkryn.reader.UserMessage
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first

internal enum class TapAction(@param:StringRes val label: Int) {
    PREVIOUS(R.string.previous_page), NEXT(R.string.next_page), SETTINGS(R.string.settings),
    MENU(R.string.reading_menu), DIRECTORY(R.string.contents), NONE(R.string.no_action)
}

internal enum class PageTurnAnimation(@param:StringRes val label: Int) {
    NONE(R.string.animation_none), COVER(R.string.animation_cover), SLIDE(R.string.animation_slide)
}

internal data class ReadingPreferences(
    val continuous: Boolean = false,
    val family: Int = 0,
    val size: Int = 22,
    val tracking: Int = 0,
    val lineGap: Int = 8,
    val paragraphGap: Int = 0,
    val horizontalMargin: Int = 8,
    val topMargin: Int = 0,
    val bottomMargin: Int = 8,
    val indent: Int = 2,
    val zones: List<TapAction> = listOf(
        TapAction.PREVIOUS, TapAction.NONE, TapAction.NEXT,
        TapAction.PREVIOUS, TapAction.MENU, TapAction.NEXT,
        TapAction.PREVIOUS, TapAction.NONE, TapAction.NEXT
    ),
    val backgroundRgb: Int? = null,
    val textRgb: Int? = null,
    val volumePages: Boolean = false,
    val keepScreenOn: Boolean = true,
    val pageTurnAnimation: PageTurnAnimation = PageTurnAnimation.NONE,
    val nightBackgroundRgb: Int? = null,
    val nightTextRgb: Int? = null
) {
    fun forLayout() = copy(zones = emptyList(), backgroundRgb = null, textRgb = null,
        nightBackgroundRgb = null, nightTextRgb = null, volumePages = false,
        keepScreenOn = false, pageTurnAnimation = PageTurnAnimation.NONE)

    fun area(x: Float, y: Float): TapAction =
        zones[(y * 3).toInt().coerceIn(0, 2) * 3 + (x * 3).toInt().coerceIn(0, 2)]
}

internal val fontNames = listOf(R.string.font_default, R.string.font_sans, R.string.font_serif, R.string.font_mono)
internal val Context.readingStore by preferencesDataStore("reading")
private val mode = booleanPreferencesKey("continuous")
private val typesetting = stringPreferencesKey("typesetting")
private val zonesKey = stringPreferencesKey("zones")
private val zonesCustomized = booleanPreferencesKey("zones_customized")
private val eyeKey = booleanPreferencesKey("eye_comfort")
private val backgroundKey = intPreferencesKey("background_rgb")
private val textKey = intPreferencesKey("text_rgb")
private val nightBackgroundKey = intPreferencesKey("night_background_rgb")
private val nightTextKey = intPreferencesKey("night_text_rgb")
private val volumeKey = booleanPreferencesKey("volume_pages")
private val keepScreenOnKey = booleanPreferencesKey("keep_screen_on")
private val pageTurnAnimationKey = stringPreferencesKey("page_turn_animation")

internal fun Context.readingPreferences() = com.zkryn.reader.backup.RestoreAccess.visible(readingStore.data).map { data ->
    val defaults = ReadingPreferences()
    val values = data[typesetting]?.split(',')?.map { it.toIntOrNull() }.orEmpty()
    fun value(index: Int, default: Int, range: IntRange) =
        values.getOrNull(index)?.takeIf { it in range } ?: default
    val zones = data[zonesKey]?.split(',')?.mapNotNull { name -> TapAction.entries.find { it.name == name } }
    ReadingPreferences(data[mode] ?: defaults.continuous,
        value(0, defaults.family, fontNames.indices), value(1, defaults.size, 14..36),
        value(2, defaults.tracking, 0..6), value(3, defaults.lineGap, 0..24),
        value(4, defaults.paragraphGap, 0..24), value(5, defaults.horizontalMargin, 0..40),
        value(6, defaults.topMargin, 0..32), value(8, value(6, defaults.bottomMargin, 0..32), 0..32),
        value(7, defaults.indent, 0..4),
        zones?.takeIf { it.size == 9 }?.let {
            if (data[zonesCustomized] != true && it == defaults.zones.toMutableList().apply { this[4] = TapAction.SETTINGS }) {
                defaults.zones
            } else it
        } ?: defaults.zones,
        data[backgroundKey], data[textKey], data[volumeKey] ?: false, data[keepScreenOnKey] ?: defaults.keepScreenOn,
        PageTurnAnimation.entries.firstOrNull { it.name == data[pageTurnAnimationKey] } ?: defaults.pageTurnAnimation,
        data[nightBackgroundKey], data[nightTextKey])
}

internal suspend fun Context.saveReadingPreferences(value: ReadingPreferences) {
    readingStore.coordinatedEdit { data -> writeReadingPreferences(data, value) }
}

internal fun writeReadingPreferences(data: MutablePreferences, value: ReadingPreferences) {
        data[mode] = value.continuous
        data[typesetting] = listOf(value.family, value.size, value.tracking, value.lineGap,
            value.paragraphGap, value.horizontalMargin, value.topMargin, value.indent, value.bottomMargin).joinToString(",")
        data[zonesKey] = value.zones.joinToString(",") { it.name }
        data[zonesCustomized] = true
        data.remove(eyeKey)
        data[volumeKey] = value.volumePages
        data[keepScreenOnKey] = value.keepScreenOn
        data[pageTurnAnimationKey] = value.pageTurnAnimation.name
        if (value.backgroundRgb == null) data.remove(backgroundKey) else data[backgroundKey] = value.backgroundRgb
        if (value.textRgb == null) data.remove(textKey) else data[textKey] = value.textRgb
        if (value.nightBackgroundRgb == null) data.remove(nightBackgroundKey) else data[nightBackgroundKey] = value.nightBackgroundRgb
        if (value.nightTextRgb == null) data.remove(nightTextKey) else data[nightTextKey] = value.nightTextRgb
}

private val chapterRulesKey = stringSetPreferencesKey("chapter_rules")
private val lastSearchKey = stringPreferencesKey("last_body_search")

internal suspend fun Context.lastBodySearch(): String? = readingStore.data.first()[lastSearchKey]

internal suspend fun Context.saveLastBodySearch(query: String?) {
    readingStore.coordinatedEdit { data ->
        if (query == null) data.remove(lastSearchKey) else data[lastSearchKey] = query
    }
}

internal suspend fun Context.globalChapterRules(): List<String> =
    readingStore.data.first()[chapterRulesKey].orEmpty().sorted()

internal suspend fun Context.storeChapterRule(rule: String) {
    readingStore.coordinatedEdit { data ->
        val rules = data[chapterRulesKey].orEmpty() + rule
        require(rules.size <= 32) { throw UserMessage(R.string.global_rule_limit) }
        data[chapterRulesKey] = rules
    }
}
