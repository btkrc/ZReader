/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.ui.reader

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.zkryn.reader.R
import com.zkryn.reader.failureText
import com.zkryn.reader.reader.Chapter
import com.zkryn.reader.reader.ChapterRecognizer
import com.zkryn.reader.reader.ChapterRule
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ChapterRulesDialog(model: ReaderModel, close: () -> Unit) {
    val context = LocalContext.current
    var pattern by remember { mutableStateOf(model.rule) }
    var samples by remember { mutableStateOf("") }
    var previews by remember { mutableStateOf<List<Chapter>?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun supported(value: String) = value.length <= ChapterRule.MAX_PATTERN &&
        (value.isBlank() || ChapterRule.compile(value) != null)
    val valid = remember(pattern) { supported(pattern.trim()) }
    fun edit(value: String) {
        pattern = value
        previews = null
        error = null
        model.previewRuleChange(value.trim().takeIf(::supported))
    }
    fun goBack() {
        model.flushRuleChange()
        close()
    }
    AlertDialog(onDismissRequest = ::goBack, title = { Text(stringResource(R.string.chapter_rules)) }, text = {
        Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
            Text(stringResource(R.string.rules_help))
            OutlinedTextField(samples, { samples = it.take(1200) }, enabled = !loading,
                label = { Text(stringResource(R.string.chapter_samples)) }, minLines = 2, maxLines = 4)
            TextButton(enabled = !loading && samples.isNotBlank(), onClick = {
                val inferred = ChapterRecognizer.infer(samples.lines())
                if (inferred == null) error = context.getString(R.string.invalid_samples)
                else edit(inferred)
            }) { Text(stringResource(R.string.generate_rule)) }
            OutlinedTextField(pattern, ::edit, enabled = !loading, isError = !valid,
                label = { Text(stringResource(R.string.custom_rule)) }, maxLines = 3)
            if (!valid) Text(stringResource(R.string.invalid_rule))
            TextButton(enabled = valid && !loading, onClick = {
                val requested = pattern.trim()
                loading = true
                previews = null
                error = null
                scope.launch {
                    try {
                        previews = model.previewChapters(requested)
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (failure: Exception) {
                        error = context.failureText(failure, R.string.preview_failed)
                    } finally {
                        loading = false
                    }
                }
            }) { Text(stringResource(R.string.preview_matches)) }
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            previews?.let { chapters ->
                if (chapters.isEmpty()) Text(stringResource(R.string.no_chapters_found))
                else {
                    Text(if (chapters.all { it.headingLength == 0 }) stringResource(R.string.automatic_sections)
                        else stringResource(R.string.preview_limit))
                    chapters.forEach { Text(it.displayTitle(isEpub = false), Modifier.padding(vertical = 3.dp)) }
                }
            }
            TextButton(enabled = valid && !loading && pattern.isNotBlank() &&
                previews?.any { it.headingLength > 0 } == true, onClick = {
                model.addGlobalChapterRule(pattern.trim())
                close()
            }) { Text(stringResource(R.string.save_global_rule)) }
        }
    }, confirmButton = { TextButton(onClick = ::goBack) { Text(stringResource(R.string.back_to_contents)) } })
}
