/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.backup

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import com.zkryn.reader.ui.bookshelf.DEFAULT_BACKGROUND_MASK
import com.zkryn.reader.ui.bookshelf.ShelfSort
import com.zkryn.reader.ui.bookshelf.shelfStore
import com.zkryn.reader.ui.reader.*
import com.zkryn.reader.ui.theme.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

internal val settingsLock = Mutex()
internal suspend fun DataStore<Preferences>.coordinatedEdit(block: (MutablePreferences) -> Unit) =
    settingsLock.withLock { RestoreAccess.requireWritable(); edit { block(it) } }

private val families = listOf("default", "sans", "serif", "mono")
private fun color(value: Int?) = value?.let { "#%06X".format(it and 0xffffff) }
private fun JSONObject.rgb(key: String) = nullStr(key)?.let {
    require(it.matches(Regex("#[0-9a-fA-F]{6}")))
    it.drop(1).toInt(16)
}
internal fun validateRule(rule: String) {
    require(rule.toByteArray().size <= 65536)
    if (rule.isNotBlank()) {
        try { java.util.regex.Pattern.compile(rule) }
        catch (e: StackOverflowError) { throw IllegalArgumentException("规则嵌套过深", e) }
    }
}
internal data class BackupSettings(val sort: ShelfSort, val resume: Boolean, val mask: Int,
    val image: String?, val theme: ThemeMode, val reading: ReadingPreferences, val rules: Set<String>) {
    fun json(): JSONObject = with(reading) {
        obj("shelf" to obj("sort" to sort.name, "resumeOnStartup" to resume, "backgroundMask" to mask,
            "backgroundImage" to image), "appearance" to obj("theme" to theme.name),
            "reading" to obj("continuous" to continuous, "family" to families[family], "size" to size,
                "tracking" to tracking, "lineGap" to lineGap, "paragraphGap" to paragraphGap,
                "horizontalMargin" to horizontalMargin, "topMargin" to topMargin, "bottomMargin" to bottomMargin,
                "indent" to indent, "zones" to JSONArray(zones.map { it.name }), "volumePages" to volumePages,
                "keepScreenOn" to keepScreenOn, "animation" to pageTurnAnimation.name,
                "day" to obj("background" to color(backgroundRgb), "text" to color(textRgb)),
                "night" to obj("background" to color(nightBackgroundRgb), "text" to color(nightTextRgb))),
            "globalChapterRules" to JSONArray(rules.sorted()))
    }

    companion object {
        fun parse(root: JSONObject): BackupSettings {
            val s = root.getJSONObject("shelf")
            val r = root.getJSONObject("reading")
            val day = r.getJSONObject("day")
            val night = r.getJSONObject("night")
            val rules = root.getJSONArray("globalChapterRules").strings()
            require(rules.size <= 32 && rules.size == rules.distinct().size)
            rules.forEach(::validateRule)
            val reading = ReadingPreferences(r.get("continuous") as Boolean,
                families.indexOf(r.str("family")).also { require(it >= 0) }, r.int("size", 14..36),
                r.int("tracking", 0..6), r.int("lineGap", 0..24), r.int("paragraphGap", 0..24),
                r.int("horizontalMargin", 0..40), r.int("topMargin", 0..32), r.int("bottomMargin", 0..32),
                r.int("indent", 0..4), r.getJSONArray("zones").strings().also { require(it.size == 9) }.map(TapAction::valueOf),
                day.rgb("background"), day.rgb("text"), r.get("volumePages") as Boolean, r.get("keepScreenOn") as Boolean,
                PageTurnAnimation.valueOf(r.str("animation")), night.rgb("background"), night.rgb("text"))
            return BackupSettings(ShelfSort.valueOf(s.str("sort")), s.get("resumeOnStartup") as Boolean,
                s.int("backgroundMask", 0..100), s.nullStr("backgroundImage")?.also { require(digestPattern.matches(it)) },
                ThemeMode.valueOf(root.getJSONObject("appearance").str("theme")), reading, rules.toSet())
        }
    }
}
internal suspend fun Context.snapshotSettings(): BackupSettings {
    val s = shelfStore.data.first()
    return BackupSettings(ShelfSort.valueOf(s[stringPreferencesKey("sort")] ?: "RECENT"),
        s[booleanPreferencesKey("resume_on_startup")] ?: false, s[intPreferencesKey("background_mask")] ?: DEFAULT_BACKGROUND_MASK,
        s[stringPreferencesKey("background_file")], ThemeMode.valueOf(appearanceStore.data.first()[stringPreferencesKey("theme")] ?: "SYSTEM"), readingPreferences().first(),
        globalChapterRules().toSet())
}

// 日志只收录恢复实际会修改的键，保留精确的缺失状态和旧版排版串。
internal class PreferenceJournal(context: Context) {
    private val stores = listOf(context.shelfStore, context.appearanceStore, context.readingStore)
    private val keys = listOf(
        listOf("sort", "resume_on_startup", "background_mask", "background_file"), listOf("theme"),
        listOf("continuous", "typesetting", "zones", "zones_customized", "eye_comfort", "background_rgb",
            "text_rgb", "night_background_rgb", "night_text_rgb", "volume_pages", "keep_screen_on",
            "page_turn_animation", "chapter_rules"))
    private fun encode(p: Preferences, names: List<String>) = JSONObject().apply {
        for ((key, value) in p.asMap()) if (key.name in names) {
            put(key.name, if (value is Set<*>) JSONArray(value.sortedBy { it.toString() }) else value)
        }
    }
    suspend fun snapshot() = JSONArray().apply {
        for (i in stores.indices) put(encode(stores[i].data.first(), keys[i]))
    }
    fun target(settings: BackupSettings, file: String?): JSONArray {
        val shelf = obj("sort" to settings.sort.name, "resume_on_startup" to settings.resume, "background_mask" to settings.mask)
        if (file != null) shelf.put("background_file", file)
        val reading = mutablePreferencesOf()
        writeReadingPreferences(reading, settings.reading)
        reading[stringSetPreferencesKey("chapter_rules")] = settings.rules
        return JSONArray().put(shelf).put(obj("theme" to settings.theme.name)).put(encode(reading, keys[2]))
    }
    suspend fun apply(snapshot: JSONArray, afterWrite: (Int) -> Unit = {}) {
        for (i in stores.indices) {
            stores[i].edit { prefs ->
            val json = snapshot.getJSONObject(i)
            for (name in keys[i]) {
                when (val v = json.opt(name)) {
                    null -> prefs.remove(stringPreferencesKey(name))
                    is Boolean -> prefs[booleanPreferencesKey(name)] = v
                    is String -> prefs[stringPreferencesKey(name)] = v
                    is Number -> prefs[intPreferencesKey(name)] = Math.toIntExact(v.toLong())
                    is JSONArray -> prefs[stringSetPreferencesKey(name)] = v.strings().toSet()
                    else -> error("设置日志无效")
                }
            }
            }
            afterWrite(i)
        }
    }
}
