/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.reader

private const val BLOCK = 4096

internal class SearchMatches(val query: String, val size: Int, private val blocks: List<LongArray>) {
    operator fun get(index: Int): Long = blocks[index / BLOCK][index % BLOCK]

    fun lowerBound(offset: Long): Int {
        var first = 0
        var end = size
        while (first < end) {
            val middle = first + (end - first) / 2
            if (get(middle) < offset) first = middle + 1 else end = middle
        }
        return first
    }
}

internal data class SearchExcerpt(val text: String, val start: Int, val end: Int)

internal fun ReadableText.search(query: String, checkpoint: () -> Unit = {}): SearchMatches {
    require(query.isNotEmpty())
    val end = length
    var offset = 0L
    var count = 0
    val blocks = mutableListOf<LongArray>()
    while (offset < end) {
        checkpoint()
        val window = page(offset, limit = 16_384 + query.length)
        if (window.text.isEmpty() || window.end <= offset) break
        var from = (offset - window.start).toInt().coerceAtLeast(0)
        while (true) {
            val hit = window.text.indexOf(query, from, ignoreCase = true)
            if (hit < 0) break
            if (count % BLOCK == 0) {
                checkpoint()
                blocks.add(LongArray(BLOCK))
            }
            blocks.last()[count % BLOCK] = window.start + hit
            count++
            from = hit + 1
        }
        if (window.end >= end) break
        offset = maxOf(offset + 1, window.start + from, window.end - query.length + 1)
    }
    return SearchMatches(query, count, blocks)
}

internal fun ReadableText.excerpt(offset: Long, queryLength: Int): SearchExcerpt {
    val window = page((offset - 18).coerceAtLeast(0), limit = 18 + queryLength + 32)
    val start = (offset - window.start).toInt().coerceIn(0, window.text.length)
    return SearchExcerpt(window.text.replace('\n', ' '), start, (start + queryLength).coerceAtMost(window.text.length))
}
