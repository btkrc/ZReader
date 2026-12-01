/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.reader

import com.google.re2j.Matcher
import com.google.re2j.Pattern
import com.google.re2j.PatternSyntaxException

internal class ChapterRule private constructor(private val matcher: Matcher) {
    private val instructions = matcher.programSize()

    fun cost(length: Int): Int = instructions * (length + 1)
    fun matches(text: String): Boolean = matcher.reset(text).matches()

    companion object {
        const val MAX_PATTERN = 256
        const val MAX_LINE = 4096
        const val LINE_BUDGET = 256 * 1024
        private const val MAX_PROGRAM = 512
        private const val MAX_EXPANSION = 16 * 1024
        private val repetition = Regex("""\{([0-9]+)(?:,([0-9]*))?\}""")

        fun compile(source: String): ChapterRule? {
            if (source.isBlank() || source.length > MAX_PATTERN) return null
            // 编译前保守估算有界重复的展开量。连字面量中的重复标记也计入预算。
            var expansion = source.length
            for (repeat in repetition.findAll(source)) {
                val upper = repeat.groups[2]?.value
                val copies = (upper?.takeIf { it.isNotEmpty() } ?: repeat.groupValues[1]).toIntOrNull()
                    ?.takeIf { it <= 1000 } ?: return null
                val factor = maxOf(1, copies + if (upper != null) 1 else 0)
                if (expansion > MAX_EXPANSION / factor) return null
                expansion *= factor
            }
            return try {
                val matcher = Pattern.compile(source).matcher("")
                if (matcher.programSize() <= MAX_PROGRAM) ChapterRule(matcher) else null
            } catch (_: PatternSyntaxException) {
                null
            }
        }
    }
}
