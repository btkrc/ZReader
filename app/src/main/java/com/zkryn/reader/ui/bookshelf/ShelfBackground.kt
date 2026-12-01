/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.ui.bookshelf

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.os.Build
import com.zkryn.reader.R
import com.zkryn.reader.UserMessage
import java.io.File

private const val MAX_SIDE = 2048
internal const val MAX_BACKGROUND_BYTES = 32L * 1024 * 1024
internal const val MAX_BACKGROUND_PIXELS = 100_000_000L

internal fun decodeShelfBackground(file: File): Bitmap {
    fun sample(width: Int, height: Int): Int {
        if (width <= 0 || height <= 0) throw UserMessage(R.string.invalid_image)
        if (width.toLong() * height > MAX_BACKGROUND_PIXELS) throw UserMessage(R.string.image_pixel_limit)
        var factor = 1
        while (maxOf(width, height).toLong() > MAX_SIDE.toLong() * factor) factor *= 2
        return factor
    }
    if (Build.VERSION.SDK_INT >= 28) {
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSampleSize(sample(info.size.width, info.size.height))
        }
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply {
        inSampleSize = sample(bounds.outWidth, bounds.outHeight)
    }) ?: throw UserMessage(R.string.decode_image_failed)
}
