/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.reader

internal data class DecodeBoundary(val end: Int, val hasGbExtension: Boolean = false)

/** 在已知字符起点上寻找块尾。Android 解码器可能消耗残字节并将其留在内部状态。 */
internal fun decodeBoundary(bytes: ByteArray, encoding: String, last: Boolean, probeGb: Boolean): DecodeBoundary {
    val end = bytes.size
    if (encoding == "GBK" || encoding == "GB18030") {
        if (last && !probeGb) return DecodeBoundary(end)
        var cursor = 0
        var extension = false
        while (cursor < end) {
            val lead = bytes[cursor].toInt() and 255
            if (lead !in 0x81..0xfe) {
                cursor++
                continue
            }
            if (cursor + 1 == end) break
            val trail = bytes[cursor + 1].toInt() and 255
            if (encoding == "GB18030" && trail in 0x30..0x39) {
                if (cursor + 2 == end) break
                val third = bytes[cursor + 2].toInt() and 255
                if (third in 0x81..0xfe) {
                    if (cursor + 3 == end) break
                    if ((bytes[cursor + 3].toInt() and 255) in 0x30..0x39) {
                        extension = true
                        cursor += 4
                        continue
                    }
                }
            }
            cursor += if (trail in 0x40..0xfe && trail != 0x7f) 2 else 1
        }
        return DecodeBoundary(if (last) end else cursor, extension)
    }
    if (last || end == 0) return DecodeBoundary(end)
    if (encoding == "UTF-8") {
        var lead = end - 1
        while (lead > 0 && end - lead < 4 && (bytes[lead].toInt() and 0xc0) == 0x80) lead--
        val width = when (bytes[lead].toInt() and 255) {
            in 0xc2..0xdf -> 2
            in 0xe0..0xef -> 3
            in 0xf0..0xf4 -> 4
            else -> 1
        }
        return DecodeBoundary(if (end - lead < width) lead else end)
    }
    if (encoding == "UTF-16LE" || encoding == "UTF-16BE") {
        val aligned = end and -2
        if (aligned < 2) return DecodeBoundary(aligned)
        val highByte = if (encoding == "UTF-16LE") aligned - 1 else aligned - 2
        return DecodeBoundary(if ((bytes[highByte].toInt() and 255) in 0xd8..0xdb) aligned - 2 else aligned)
    }
    return DecodeBoundary(end)
}
