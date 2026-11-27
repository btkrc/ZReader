package com.zkryn.reader.reader

/** 仅保存候选标题和分段位置。正文仍由原文件索引提供。 */
internal class ChapterRecognizer(rule: String, globalRules: List<String>) {
    private data class Candidate(val chapter: Chapter, val number: Int?, val isolated: Boolean)
    private class Group(val pattern: Regex?, val adaptive: Boolean = false) {
        val hits = ArrayList<Candidate>()
    }

    private val explicit = rule.takeIf { it.isNotBlank() }?.let { Group(Regex(it)) }
    private val builtIns = listOf(
        Group(Regex(TxtDocument.DEFAULT_RULE)),
        Group(Regex("""^(?:第\s*[$digits]+\s*[章節回卷部篇話集]|(?i:episode|part|book)\s+[$digits]+).*""")),
        Group(Regex("""^[0-9０-９]{1,6}[.、:：]\s*\S.{0,60}$"""), adaptive = true)
    )
    private val rules = globalRules.distinct().take(32).mapNotNull {
        runCatching { Group(Regex(it)) }.getOrNull()
    }
    private val adaptive = LinkedHashMap<String, Group>()
    private val segments = arrayListOf(0L)
    private var previousBlank = true

    fun boundary(offset: Long) {
        if (offset - segments.last() >= 12_000 && segments.size < 100_000) segments.add(offset)
    }

    fun line(raw: CharSequence, offset: Long) {
        boundary(offset)
        val blankBefore = previousBlank
        previousBlank = raw.isBlank()
        if (previousBlank || raw.length > 160) return
        val first = raw.indexOfFirst { !it.isWhitespace() }
        val head = raw[first]
        if (explicit == null && rules.isEmpty() && head !in "第序楔尾后Cc卷附【［[（(-—EePpBb"
            && !head.isDigit() && head !in "零〇一二三四五六七八九十百千两" && !blankBefore) return
        val title = raw.toString().trim()
        var candidate: Candidate? = null
        fun offer(group: Group) {
            if (group.hits.size >= 100_000) return
            val match = candidate ?: Candidate(Chapter(title, offset, raw.length),
                ordinal.find(title)?.value?.let(::numberOf), blankBefore).also { candidate = it }
            group.hits.add(match)
        }
        explicit?.let { if (it.pattern!!.matches(title)) offer(it); return }
        for (group in builtIns) if (group.pattern!!.matches(title)) offer(group)
        for (group in rules) if (group.pattern!!.matches(title)) offer(group)
        if (title.length > 70 || title.last() in "。！？!?；;") return
        val match = adaptiveHeading.matchEntire(title) ?: return
        val prefix = match.groupValues[1]
        val suffix = match.groupValues[3]
        if (prefix.isEmpty() && suffix.isEmpty()) return
        val key = prefix.lowercase() + "|" + suffix
        val group = adaptive[key] ?: if (adaptive.size < 32) Group(null, adaptive = true).also {
            adaptive[key] = it
        } else return
        offer(group)
    }

    fun result(length: Long, complete: Boolean): List<Chapter> {
        val selected = if (explicit != null) explicit.hits else {
            val conventional = (builtIns + rules).maxByOrNull { score(it, length) }
            if (conventional != null && score(conventional, length) >= 4) conventional.hits
            else adaptive.values.maxByOrNull { score(it, length) }?.takeIf { score(it, length) >= 7 }?.hits
        }
        if (!selected.isNullOrEmpty()) return selected.map { it.chapter }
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
        private const val digits = "0-9０-９零〇一二三四五六七八九十百千万两"
        private val ordinal = Regex("[$digits]+")
        private val adaptiveHeading = Regex("""^([^$digits]{0,12}?)([$digits]{1,12})([\s.、:：章回集话卷幕节篇)）】\-—]*)(?:.{0,52})$""")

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
