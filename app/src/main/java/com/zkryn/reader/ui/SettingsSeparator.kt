/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
internal fun SettingWithSeparator(divide: Boolean = true, spacing: Dp = 0.dp, content: @Composable () -> Unit) {
    val color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .58f)
    val separator = if (divide) Modifier.testTag("settings-item-separator").drawWithContent {
        drawContent()
        val inset = 12.dp.toPx()
        val stroke = 1.dp.toPx()
        if (size.width > inset * 2) {
            val y = size.height - spacing.toPx() - stroke / 2
            drawLine(color, Offset(inset, y), Offset(size.width - inset, y), stroke)
        }
    } else Modifier
    val bottom = if (divide && spacing > 0.dp) spacing * 2 + 1.dp else 0.dp
    Box(Modifier.fillMaxWidth().then(separator).padding(bottom = bottom)) { content() }
}
