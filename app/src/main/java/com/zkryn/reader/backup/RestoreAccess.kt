/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.backup

import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.zkryn.reader.R
import com.zkryn.reader.data.ReaderCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.*

// 多窗口可能同时保有书架和阅读页。恢复提交期间禁止新阅读会话进入。
internal object RestoreAccess {
    private val published = MutableStateFlow(true)
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun <T> visible(flow: Flow<T>): Flow<T> = published.flatMapLatest { ready ->
        if (ready) flow else emptyFlow()
    }
    fun requireWritable() { if (needsRecovery) throw java.io.IOException("需要完成中断恢复") }
    private var readers = 0
    @Volatile var applying = false
        private set
    @Volatile var needsRecovery = false
        private set

    @Synchronized fun enterReader(): Boolean {
        if (applying || needsRecovery) return false
        readers++
        return true
    }
    @Synchronized fun leaveReader() { check(readers > 0); readers-- }
    @Synchronized fun begin() {
        check(readers == 0 && !applying && !needsRecovery)
        applying = true
        published.value = false
    }
    @Synchronized fun end(pending: Boolean) {
        needsRecovery = pending
        applying = false
        published.value = !pending
    }
    @Synchronized fun recovered() { needsRecovery = false; published.value = true }
}

internal fun ComponentActivity.deferForRecovery(): Boolean {
    if (!RestoreAccess.applying && !RestoreAccess.needsRecovery && !RestoreJournal.pending(this)) {
        ReaderCache.from(applicationContext).scheduleStartupCleanup()
        return false
    }
    lifecycleScope.launch {
        try {
            RestoreJournal.recover(applicationContext)
            RestoreAccess.recovered()
            recreate()
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) {
            Toast.makeText(this@deferForRecovery, R.string.restore_retry_needed, Toast.LENGTH_LONG).show()
            finish()
        }
    }
    return true
}
