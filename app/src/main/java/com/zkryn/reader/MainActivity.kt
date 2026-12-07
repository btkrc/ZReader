/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader

import android.os.Bundle
import com.zkryn.reader.backup.deferForRecovery
import android.content.Intent
import androidx.activity.viewModels
import com.zkryn.reader.ui.bookshelf.ShelfModel
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withResumed
import androidx.core.view.WindowCompat
import com.zkryn.reader.ui.bookshelf.BookshelfScreen
import com.zkryn.reader.ui.reader.ReaderActivity
import com.zkryn.reader.ui.theme.ZReaderTheme
import com.zkryn.reader.ui.theme.LocalNightTheme
import com.zkryn.reader.data.ReaderCache
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var recoveryOnly = false
    private val shelf: ShelfModel by viewModels()
    private val backup: com.zkryn.reader.ui.bookshelf.BackupModel by viewModels()
    private var checkingStartup by mutableStateOf(false)
    private var openingStartupReader by mutableStateOf(false)

    override fun onResume() {
        openingStartupReader = false
        super.onResume()
        if (recoveryOnly) return
        ReaderCache.from(this).scheduleCheck(applicationContext)
        if (!checkingStartup) shelf.refreshOnResume()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        recoveryOnly = deferForRecovery()
        if (recoveryOnly) return
        enableEdgeToEdge()
        checkingStartup = !startupChecked && savedInstanceState == null && isTaskRoot
        startupChecked = true
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        setContent {
            ZReaderTheme {
                val night = LocalNightTheme.current
                SideEffect {
                    bars.isAppearanceLightStatusBars = !night
                    bars.isAppearanceLightNavigationBars = !night
                }
                if (checkingStartup) Surface(Modifier.fillMaxSize()) {}
                else BookshelfScreen(shelf, backup, showLoadingIndicator = !openingStartupReader)
            }
        }
        if (checkingStartup) lifecycleScope.launch {
            val book = shelf.startupBook()
            lifecycle.withResumed {
                openingStartupReader = book != null
                checkingStartup = false
                if (book == null) shelf.refresh() else startActivity(
                    Intent(this@MainActivity, ReaderActivity::class.java)
                        .putExtra("bookUri", book.uri)
                        .putExtra(ReaderActivity.AUTO_RESUME_EXTRA, true)
                )
            }
        }
    }

    private companion object {
        var startupChecked = false
    }
}
