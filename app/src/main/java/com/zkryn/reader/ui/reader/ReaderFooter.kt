package com.zkryn.reader.ui.reader

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zkryn.reader.reader.Chapter

internal data class ReadingChapter(val name: String, val start: Long, val end: Long)

internal fun currentChapterIndex(chapters: List<Chapter>, position: Long): Int {
    val found = chapters.binarySearchBy(position) { it.offset }
    return if (found >= 0) found else -found - 2
}

internal fun currentChapter(chapters: List<Chapter>, position: Long, length: Long, title: String): ReadingChapter {
    val index = currentChapterIndex(chapters, position)
    val chapter = chapters.getOrNull(index)
    return ReadingChapter(chapter?.title ?: title.ifBlank { "正文" },
        chapter?.offset ?: 0, chapters.getOrNull(index + 1)?.offset ?: length)
}

@Composable
internal fun ReaderFooter(
    model: ReaderModel, ink: Color, margin: Int, continuous: Boolean,
    position: Long? = null, end: Long? = null, pages: List<Long> = emptyList()
) {
    val offset = position ?: model.scrollOffset ?: model.page?.start ?: 0
    val chapter = currentChapter(model.chapters, offset, model.length, model.title)
    val percent = remember(offset, end, model.length, model.indexing) { model.readingPercent(offset, end ?: offset) }
    val found = pages.binarySearch(offset)
    val pageNumber = (if (found >= 0) found + 1 else -found - 1).coerceAtLeast(1)
    val progress = if (model.indexing) "—%" else "${percent}%"
    val numbers = when {
        continuous -> progress
        pages.isEmpty() -> "—/—  $progress"
        else -> "${pageNumber}/${pages.size}  $progress"
    }
    val color = ink.copy(alpha = ink.alpha * .62f)
    val style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, lineHeight = 13.sp, platformStyle = androidx.compose.ui.text.PlatformTextStyle(includeFontPadding = true))
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val footerHeight = remember(measurer, density, style) {
        with(density) { measurer.measure("国阅 Ag 09/100% 🀄", style, maxLines = 1).size.height.toDp() }
    }
    Row(Modifier.fillMaxWidth().padding(start = margin.dp, end = margin.dp, bottom = 3.dp).height(footerHeight).testTag("reader-footer"),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(chapter.name.replace('\n', ' '), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = style, color = color)
        Text(numbers, Modifier.testTag("reader-footer-numbers"), maxLines = 1, style = style, color = color)
    }
}
