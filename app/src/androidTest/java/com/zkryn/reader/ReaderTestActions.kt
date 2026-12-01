/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeTestRule

internal val readyReader = hasTestTag("paged-body") and hasStateDescription("正文可读")

internal fun ComposeTestRule.awaitReader(timeout: Long = 20_000) {
    waitUntil(timeout) { onAllNodes(readyReader).fetchSemanticsNodes().isNotEmpty() }
}

internal fun ComposeTestRule.readerMenu() =
    onNodeWithTag("paged-body").performTouchInput { click(center) }

internal fun ComposeTestRule.readerNext() =
    onNode(readyReader).performTouchInput { click(Offset(width * .9f, height * .5f)) }
