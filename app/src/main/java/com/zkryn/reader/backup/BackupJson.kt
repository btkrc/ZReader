/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.backup

import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStreamReader
import java.io.FilterReader
import java.io.Reader
import java.util.UUID

internal fun obj(vararg fields: Pair<String, Any?>) = JSONObject().apply {
    for ((key, value) in fields) put(key, value ?: JSONObject.NULL)
}
internal fun JSONObject.str(key: String) = get(key) as String
internal fun JSONObject.nullStr(key: String) = get(key).takeUnless { it === JSONObject.NULL } as String?
internal fun JSONObject.num(key: String) = get(key) as Long
internal fun JSONObject.int(key: String, range: IntRange): Int =
    num(key).also { require(it in range.first.toLong()..range.last.toLong()) }.toInt()
internal fun JSONArray.strings() = List(length()) { get(it) as String }
internal fun uuid(value: String): String = UUID.fromString(value).toString().also { require(it == value) }

// 在平台读取器为完整词元分配字符串之前限制其输入长度。
private class TokenBoundedReader(input: Reader) : FilterReader(input) {
    private var quoted = false
    private var escaped = false
    private var length = 0
    override fun read(buffer: CharArray, offset: Int, count: Int): Int {
        val n = super.read(buffer, offset, count)
        for (i in offset until offset + n) {
            val c = buffer[i]
            if (quoted) {
                require(++length <= 6 * 65536)
                if (escaped) escaped = false
                else if (c == '\\') escaped = true
                else if (c == '"') { quoted = false; length = 0 }
            } else if (c == '"') { quoted = true; length = 0 }
            else if (c.isLetterOrDigit() || c in "+.-") require(++length <= 128)
            else length = 0
        }
        return n
    }
}

// 大数组逐条消费；每条记录也有独立的对象数量上限。
internal class StrictJson(file: File, private val checkpoint: () -> Unit = {}) : AutoCloseable {
    private val reader = JsonReader(TokenBoundedReader(InputStreamReader(file.inputStream(), Charsets.UTF_8.newDecoder())))
    private var recordNodes = 0
    private var budget = 2_000_000
    private fun token() {
        require(--budget >= 0)
        if (budget % 1024 == 0) checkpoint()
    }
    private fun bounded(value: String): String {
        require(value.length <= 65536)
        var utf8 = 0
        var i = 0
        while (i < value.length) {
            val c = value[i++]
            utf8 += when {
                c.code < 0x80 -> 1
                c.code < 0x800 -> 2
                c.isHighSurrogate() -> {
                    require(i < value.length && value[i++].isLowSurrogate())
                    4
                }
                else -> {
                    require(!c.isLowSurrogate())
                    3
                }
            }
        }
        require(utf8 <= 65536)
        return value
    }
    fun fields(block: (String) -> Unit) {
        token()
        reader.beginObject()
        val seen = HashSet<String>()
        while (reader.hasNext()) {
            token()
            val key = bounded(reader.nextName())
            require(seen.size < 4096 && seen.add(key))
            block(key)
        }
        reader.endObject()
    }
    fun rows(limit: Int, block: (JSONObject) -> Unit) {
        reader.beginArray()
        var count = 0
        while (reader.hasNext()) {
            require(++count <= limit)
            recordNodes = 0
            block(value(depth = 3) as JSONObject)
        }
        reader.endArray()
    }
    fun value(depth: Int = 1, keep: Boolean = true): Any {
        token()
        require(depth <= 16)
        if (depth == 1) recordNodes = 0
        if (keep) require(++recordNodes <= 8192)
        return when (reader.peek()) {
            JsonToken.BEGIN_OBJECT -> {
                val result = JSONObject()
                fields { key ->
                    val v = value(depth + 1, keep)
                    if (keep) result.put(key, v)
                }
                result
            }
            JsonToken.BEGIN_ARRAY -> {
                val result = JSONArray()
                reader.beginArray()
                while (reader.hasNext()) {
                    val v = value(depth + 1, keep)
                    if (keep) result.put(v)
                }
                reader.endArray()
                result
            }
            JsonToken.STRING -> bounded(reader.nextString())
            JsonToken.BOOLEAN -> reader.nextBoolean()
            JsonToken.NUMBER -> reader.nextString().let { n ->
                require(n.length <= 128)
                n.toLongOrNull() ?: java.math.BigDecimal(n)
            }
            JsonToken.NULL -> { reader.nextNull(); JSONObject.NULL }
            else -> error("JSON 结构无效")
        }
    }
    fun end() { require(reader.peek() == JsonToken.END_DOCUMENT) }
    override fun close() = reader.close()
}
internal fun jsonObject(file: File) = StrictJson(file).use { input ->
    (input.value() as JSONObject).also { input.end() }
}
