/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader

import android.content.Context
import androidx.annotation.StringRes
import java.io.IOException

internal class UserMessage(@param:StringRes val resource: Int, cause: Throwable? = null, vararg val args: Any) :
    IOException(cause)

internal fun Context.failureText(error: Throwable, @StringRes fallback: Int): String =
    if (error is UserMessage) getString(error.resource, *error.args) else getString(fallback)
