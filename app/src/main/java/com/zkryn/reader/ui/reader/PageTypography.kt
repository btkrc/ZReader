/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.ui.reader

/** 分页范围在调用前已经确定，行间增量不得改变正文范围。 */
internal fun ChineseLayout.Plan.bottomSpacing(height: Int, baseline: Float, ordinary: Boolean): Float {
    if (!ordinary || rows.size < 2) return 0f
    return ((height - this.height) / (rows.size - 1)).coerceIn(0f, baseline * .10f)
}
