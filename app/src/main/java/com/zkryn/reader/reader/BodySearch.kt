package com.zkryn.reader.reader

data class SearchMatch(val offset: Long, val excerpt: String)
data class SearchBatch(val matches: List<SearchMatch>, val nextOffset: Long?)

fun ReadableText.search(query: String, start: Long = 0, checkpoint: () -> Unit = {}): SearchBatch {
    require(query.length in 1..128)
    val end = length
    var offset = start.coerceIn(0, end)
    val matches = mutableListOf<SearchMatch>()
    while (offset < end) {
        checkpoint()
        val window = page(offset, limit = 16_384)
        if (window.text.isEmpty() || window.end <= offset) break
        var from = (offset - window.start).toInt().coerceAtLeast(0)
        while (true) {
            val hit = window.text.indexOf(query, from, ignoreCase = true)
            if (hit < 0) break
            val at = window.start + hit
            val excerpt = window.text.substring((hit - 18).coerceAtLeast(0),
                (hit + query.length + 30).coerceAtMost(window.text.length)).replace('\n', ' ')
            matches.add(SearchMatch(at, excerpt))
            from = hit + 1
            if (matches.size == 100) return SearchBatch(matches, at + 1)
        }
        if (window.end >= end) break
        offset = maxOf(window.start + from, window.end - query.length + 1)
    }
    return SearchBatch(matches, null)
}
