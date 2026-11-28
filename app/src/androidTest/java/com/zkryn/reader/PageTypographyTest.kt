package com.zkryn.reader

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import androidx.test.platform.app.InstrumentationRegistry
import com.zkryn.reader.ui.reader.ReadingPreferences
import com.zkryn.reader.ui.reader.bodyHeight
import com.zkryn.reader.ui.reader.formatBody
import com.zkryn.reader.ui.reader.pageLines
import org.junit.Assert.*
import org.junit.Test

class PageTypographyTest {
    @Test
    fun zeroParagraphGapAndJustificationHaveSeparateMetrics() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val measure = TextMeasurer(createFontFamilyResolver(context), Density(1f), LayoutDirection.Ltr)
        val prefs = ReadingPreferences(paragraphGap = 0)
        val style = TextStyle(fontSize = 18.sp, lineHeight = 26.sp, letterSpacing = 1.sp)
        val raw = "松风穿过树林，山谷中回响着溪流的声音。".repeat(3) + "\n\n　\n再往前便是青石桥。"
        val formatted = formatBody(raw, prefs, false)
        assertEquals(1, formatted.text.text.count { it == '\n' })
        val width = 185
        val layout = measure.measure(formatted.text, style, constraints = Constraints(maxWidth = width))
        val natural = layout.bodyHeight(0f)
        assertEquals(layout.size.height.toFloat(), natural)
        assertEquals(natural + 13f, layout.bodyHeight(13f))
        val full = pageLines(layout, measure, style, width, natural.toInt() + 10,
            0f, 1f, lastContinues = false, bottomAlign = true) { it }
        val short = pageLines(layout, measure, style, width, natural.toInt() + 150,
            0f, 1f, lastContinues = false, bottomAlign = false) { it }
        assertTrue(full.size >= 4)
        assertTrue(full.first().layout.size.width >= width - 4)
        assertTrue(full.last().layout.size.width < width - 10)
        assertTrue(full.last().top > short.last().top)
        assertEquals(full.first().top, short.first().top)
        assertTrue("行宽 ${full.map { it.layout.size.width }} 超过 $width", full.all { it.layout.size.width <= width })
    }
}
