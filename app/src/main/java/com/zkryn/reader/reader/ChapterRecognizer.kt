/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.reader

/** 仅保存候选标题和分段位置。正文仍由原文件索引提供。 */
internal class ChapterRecognizer(rule: String, globalRules: List<String>) {
    private data class Candidate(val chapter: Chapter, val number: Int?, val isolated: Boolean)
    private class Group(val pattern: Regex?, val adaptive: Boolean = false) {
        val hits = ArrayList<Candidate>()
    }

    private val explicit = ChapterRule.compile(rule)?.let { it to Group(null) }
    private val builtIns = listOf(
        Group(Regex(TxtDocument.DEFAULT_RULE)),
        Group(Regex("""^(?:第\s*[$digits]+\s*[章节節回卷部篇話集]|(?i:episode|part|book)\s+[$digits]+).*""")),
        Group(Regex("""^[0-9０-９]{1,6}[.、:：]\s*\S.{0,60}$"""), adaptive = true)
    )
    private val rules = if (explicit != null) emptyList() else globalRules.distinct().take(32).mapNotNull { text ->
        ChapterRule.compile(text)?.let { it to Group(null) }
    }
    private val volumes = Group(null)
    private val adaptive = LinkedHashMap<String, Group>()
    private val segments = arrayListOf(0L)
    private var previousBlank = true
    private var pendingVolume: Candidate? = null
    // 自定义规则匹配完整原行，自动识别只需保留足够的标题候选字符。
    private val hasCustomRules = explicit != null || rules.isNotEmpty()
    val lineLimit = if (hasCustomRules) ChapterRule.MAX_LINE else 161

    fun boundary(offset: Long) {
        if (offset - segments.last() >= 12_000 && segments.size < MAX_ENTRIES) segments.add(offset)
    }

    fun line(raw: CharSequence, offset: Long, truncated: Boolean = false) {
        boundary(offset)
        val blankBefore = previousBlank
        previousBlank = !truncated && raw.isBlank()
        pendingVolume?.let { if (previousBlank) offer(volumes, it) }
        pendingVolume = null
        if (previousBlank || truncated) return
        val first = raw.indexOfFirst { !it.isWhitespace() }
        val head = raw[first]
        if (explicit == null && rules.isEmpty() && head !in "第序楔尾后Cc卷附【［[（(-—EePpBb" &&
            !head.isDigit() && head !in "零〇一二三四五六七八九十百千两" && !blankBefore) {
            val ordinalStart = raw.indexOf('第', first + 1)
            if (ordinalStart !in first + 1..first + 31) return
        }
        val title = raw.toString().trim()
        fun candidate(number: Int? = ordinal.find(title)?.value?.let(::numberOf)): Candidate {
            val preview = title.take(MAX_STORED_TITLE).let { if (it.last().isHighSurrogate()) it.dropLast(1) else it }
            return Candidate(Chapter(preview, offset, raw.length), number, blankBefore)
        }
        explicit?.let { (rule, group) ->
            if (rule.cost(title.length) <= ChapterRule.LINE_BUDGET && rule.matches(title)) offer(group, candidate())
        }
        var customCandidate: Candidate? = null
        var budget = ChapterRule.LINE_BUDGET
        for ((rule, group) in rules) {
            val cost = rule.cost(title.length)
            if (cost > budget) continue
            budget -= cost
            if (rule.matches(title)) {
                val matched = customCandidate ?: candidate().also { customCandidate = it }
                offer(group, matched)
            }
        }
        if (raw.length > 160 || title.length > 64) return
        val heading = numberedPrefix.find(title)
        val prefixed = if (heading == null && explicit == null && '第' in title) prefixedHeading.matchEntire(title) else null
        val tail = prefixed?.groupValues?.get(2) ?: if (heading == null) title else title.substring(heading.range.last + 1)
        // 「回合」是一个计数单位。独立的「回」仍可接无空格标题，显式规则仍可匹配原行。
        if (heading?.groupValues?.get(1) == "回" && tail.startsWith('合')) return
        val label = tail.trimStart()
        val volume = heading?.groupValues?.get(1) == "卷"
        val nestedChapter = if (volume) chapterAfterVolume.find(label) else null
        if (volume && nestedChapter == null &&
            (title.length > 40 || volumeNarration.containsMatchIn(label))) return
        if ((heading != null || prefixed != null) && label.firstOrNull()?.let { it in "，,。；;！？!?" } == true &&
            label.dropWhile { it in "，,。；;！？!?" }.isNotBlank()) return
        if (looksLikeProse(label)) return

        val standaloneVolume = volume && nestedChapter == null && !volumeWithSpecialChapter.containsMatchIn(label)
        if (standaloneVolume) {
            val entry = candidate()
            val marked = entry.copy(chapter = entry.chapter.copy(isVolume = true))
            if (blankBefore || tail.firstOrNull()?.isLetterOrDigit() != true) offer(volumes, marked)
            else pendingVolume = marked
            return
        }
        if (explicit != null) return
        if (prefixed != null) {
            if (label.lastOrNull()?.let { it in "。；;" } == true) return
            val entry = candidate(numberOf(prefixed.groupValues[1]))
            offer(builtIns[0], entry)
            offer(builtIns[1], entry)
            return
        }

        offerAutomatic(title) {
            if (nestedChapter == null) candidate() else candidate(numberOf(nestedChapter.groupValues[1]))
        }
    }

    private fun offer(group: Group, candidate: Candidate) {
        if (group.hits.size < MAX_ENTRIES) group.hits.add(candidate)
    }

    private inline fun offerAutomatic(title: String, create: () -> Candidate) {
        var matched: Candidate? = null
        for (group in builtIns) if (group.pattern!!.matches(title)) {
            val candidate = matched ?: create().also { matched = it }
            offer(group, candidate)
        }
        if (title.last() in "。！？!?；;") return
        val match = adaptiveHeading.matchEntire(title) ?: return
        val prefix = match.groupValues[1]
        val suffix = match.groupValues[3]
        if (prefix.isEmpty() && suffix.isEmpty()) return
        val key = prefix.lowercase() + "|" + suffix
        val group = adaptive[key] ?: if (adaptive.size < 32) Group(null, adaptive = true).also {
            adaptive[key] = it
        } else return
        offer(group, matched ?: create())
    }

    fun result(length: Long, complete: Boolean): List<Chapter> {
        val selected = if (explicit != null) explicit.second.hits else {
            val conventional = (builtIns + rules.map { it.second }).maxByOrNull { score(it, length) }
            if (conventional != null && score(conventional, length) >= 4) conventional.hits
            else adaptive.values.maxByOrNull { score(it, length) }?.takeIf { score(it, length) >= 7 }?.hits
        }
        if (!selected.isNullOrEmpty() || volumes.hits.isNotEmpty()) {
            val chapters = selected.orEmpty().map { it.chapter }
            if (volumes.hits.isEmpty()) return chapters
            val volumeEntries = volumes.hits.map { it.chapter }
            return (volumeEntries + chapters).distinctBy { it.offset }.sortedBy { it.offset }.take(MAX_ENTRIES)
        }
        if (!complete || length == 0L) return emptyList()
        return segments.filter { it < length }.mapIndexed { index, offset ->
            Chapter("第 ${index + 1} 段", offset, 0)
        }
    }

    private fun score(group: Group, length: Long): Int {
        val hits = group.hits
        if (hits.isEmpty()) return 0
        if (hits.size <= 2 && length < 200_000 && !group.adaptive) return 4
        val hops = hits.size - 1
        var gaps = 0
        var sequence = 0
        for (i in 1 until hits.size) {
            val a = hits[i - 1]
            val b = hits[i]
            if (b.chapter.offset - a.chapter.offset >= 100) gaps++
            if (a.number != null && b.number == a.number + 1) sequence++
        }
        if (group.adaptive && (hits.size < 3 || sequence * 2 < hops)) return 0
        if (length > 200_000 && (hits.size < 3 || gaps * 2 < hops)) return 0
        return (hits.size.coerceAtMost(80) + gaps.coerceAtMost(30) + sequence.coerceAtMost(30) * 2 +
            hits.count { it.isolated }.coerceAtMost(12) - (hops - gaps).coerceAtMost(25))
    }

    companion object {
        const val MAX_ENTRIES = 100_000
        const val MAX_STORED_TITLE = 160
        private const val digits = "0-9０-９零〇一二三四五六七八九十百千万两"
        private const val prefix = """[\p{L}\p{N}·・][\p{L}\p{N}·・\p{Zs}\t]{0,29}?[\p{Zs}\t]+"""
        private const val chapterNumber = """第[\p{Zs}\t]*[$digits]+[\p{Zs}\t]*[章节節回]"""
        private val prefixedHeading = Regex("""^${prefix}第[\p{Zs}\t]*([$digits]+)[\p{Zs}\t]*[章节節回]([\p{Zs}\t].*)?$""")
        private val sampleHeading = Regex("""^(?:$prefix)?$chapterNumber.*$""")
        private val volumeWithSpecialChapter = Regex("""(?:^|\s)(?:终章|尾声|后记|序章)(?:$|\s|[！!。])""")
        private val ordinal = Regex("[$digits]+")
        private val numberedPrefix = Regex("""^第\s*[$digits]+\s*([章节節回卷篇話话集]|部分?)""")
        private val chapterAfterVolume = Regex("""第\s*([$digits]+)\s*[章节節回]""")
        private val volumeNarration = Regex("""^(?:(?:已经|终于|即将|正式)?(?:结束了|结束(?=$|[，,。！？!；;\s])|完结了|开始了|写完了|到此为止))""")
        private val adaptiveHeading = Regex("""^([^$digits]{0,12}?)([$digits]{1,12})([\s.、:：章回集话卷幕节篇)）】\-—]*)(?:.{0,52})$""")

        private fun looksLikeProse(label: String): Boolean {
            val phrase = label.trimEnd { it.isWhitespace() || it in "。！？!?；;…）)”’」』" }
            if (phrase.length < 20) return false
            if (phrase.any { it == '。' || it == '；' || it == ';' }) return true
            return phrase.length >= 26 && phrase.count { it in "，,！？!?" } >= 2
        }

        private fun numberOf(raw: String): Int? {
            val decimals = raw.map { Character.digit(it, 10) }
            if (decimals.all { it >= 0 }) return decimals.fold(0L) { total, digit ->
                (total * 10 + digit).coerceAtMost(Int.MAX_VALUE.toLong())
            }.toInt()
            var value = 0
            var digit = 0
            for (char in raw) {
                val unit = when (char) { '十' -> 10; '百' -> 100; '千' -> 1000; '万' -> 10000; else -> 0 }
                if (unit > 0) { value += (if (digit == 0) 1 else digit) * unit; digit = 0 }
                else digit = "零一二三四五六七八九".indexOf(if (char == '两') '二' else if (char == '〇') '零' else char).coerceAtLeast(0)
            }
            return value + digit
        }

        fun infer(samples: List<String>): String? {
            val clean = samples.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            if (clean.size < 2 || clean.any { it.length > 160 }) return null
            if (clean.all(sampleHeading::matches)) return "^(?:$prefix)?$chapterNumber.*$"
            val matches = clean.map { ordinal.find(it) ?: return null }
            val prefix = clean.first().substring(0, matches.first().range.first)
            if (clean.indices.any { clean[it].substring(0, matches[it].range.first) != prefix }) return null
            var suffix = clean.first().substring(matches.first().range.last + 1)
            for (i in clean.indices.drop(1)) {
                val tail = clean[i].substring(matches[i].range.last + 1)
                suffix = suffix.commonPrefixWith(tail)
            }
            suffix = suffix.takeWhile { !it.isLetterOrDigit() || it in "章节回卷部篇话幕集" }
            if (prefix.isEmpty() && suffix.isEmpty()) return null
            return "^" + Regex.escape(prefix) + "[$digits]+" + Regex.escape(suffix) + ".*$"
        }
    }
}
