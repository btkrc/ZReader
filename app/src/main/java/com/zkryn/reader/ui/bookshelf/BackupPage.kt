/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.ui.bookshelf

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.zkryn.reader.R
import com.zkryn.reader.backup.*
import com.zkryn.reader.data.safRead
import com.zkryn.reader.failureText
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock

internal class BackupModel(private val app: Application) : AndroidViewModel(app) {
    private val service = LocalBackup(app)
    private var task: Job? = null
    var busy by mutableStateOf(false)
        private set
    var committing by mutableStateOf(false)
        private set
    var preview by mutableStateOf<BackupPreview?>(null)
        private set
    var result by mutableStateOf<AssociationResult?>(null)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var revision by mutableIntStateOf(0)
        private set
    private var source: Uri? = null
    var overwriteTarget by mutableStateOf<Uri?>(null)
        private set

    fun cancel() { if (!committing) task?.cancel() }
    fun dismissPreview() { preview = null; source = null }
    fun export(uri: Uri) = run(R.string.backup_export_failed) {
        if (service.needsOverwrite(uri)) overwriteTarget = uri else writeExport(uri, false)
    }
    fun dismissOverwrite() { overwriteTarget = null }
    fun confirmOverwrite() {
        val uri = overwriteTarget ?: return
        dismissOverwrite()
        run(R.string.backup_export_failed) { writeExport(uri, true) }
    }
    private suspend fun writeExport(uri: Uri, overwrite: Boolean) {
        service.export(uri, overwrite) { committing = true }
        message = app.getString(R.string.backup_export_done)
    }
    fun inspect(uri: Uri) = run(R.string.backup_read_failed) {
        dismissPreview()
        preview = service.preview(uri)
        source = uri
    }
    fun restore(trusted: Boolean) {
        val document = source ?: return
        val confirmed = preview ?: return
        run(R.string.backup_restore_failed) {
            dismissPreview()
            service.restore(document, confirmed, trusted) { committing = true }
            committing = false
            revision++
            result = AssociationResult(0, confirmed.plan.pending, confirmed.plan.ambiguous.size, 0)
            message = app.getString(R.string.backup_restore_done)
            if (confirmed.plan.pending > 0 || confirmed.snapshot.books.any { it.fileUri == null }) {
                try {
                    val tree = validSavedTree()
                    if (tree != null) result = scan(tree, pendingOnly = true)
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (failure: Exception) {
                    message = app.getString(R.string.backup_restore_done) + "\n" +
                        app.failureText(failure, R.string.backup_associate_failed)
                }
            }
        }
    }
    fun associate(tree: Uri, modes: Int) = run(R.string.backup_associate_failed) {
        result = null
        withContext(Dispatchers.IO) {
            if (!hasReadGrant(tree)) {
                if (modes and safRead == 0) throw SecurityException()
                app.contentResolver.takePersistableUriPermission(tree, safRead)
            }
        }
        result = scan(tree)
    }

    fun associateFromSavedDirectory(chooseDirectory: () -> Unit) = run(R.string.backup_associate_failed) {
        result = null
        val tree = validSavedTree()
        if (tree == null) chooseDirectory() else result = scan(tree)
    }

    private fun hasReadGrant(tree: Uri) =
        app.contentResolver.persistedUriPermissions.any { it.uri == tree && it.isReadPermission }

    private suspend fun validSavedTree(): Uri? = withContext(Dispatchers.IO) {
        val tree = app.savedBookDirectory()?.tree ?: return@withContext null
        if (!hasReadGrant(tree)) return@withContext null
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        try {
            tree.takeIf { app.contentResolver.getType(root) == DocumentsContract.Document.MIME_TYPE_DIR }
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: java.io.FileNotFoundException) {
            null
        }
    }

    private suspend fun scan(tree: Uri, pendingOnly: Boolean = false): AssociationResult =
        try {
            withContext(Dispatchers.IO) {
                val job = currentCoroutineContext().job
                shelfWriteLock.withLock {
                    RestoreAccess.requireWritable()
                    app.associateSources(tree, pendingOnly) { job.ensureActive() }
                }
            }
        } finally { revision++ }

    private fun run(error: Int, operation: suspend () -> Unit) {
        if (busy) return
        busy = true
        committing = false
        message = null
        task = viewModelScope.launch {
            try { operation() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                message = app.failureText(e, if (RestoreJournal.pending(app)) R.string.restore_retry_needed else error)
            } finally {
                busy = false
                committing = false
            }
        }
    }
}

internal object ReadBookTree : androidx.activity.result.contract.ActivityResultContract<Uri?, Pair<Uri, Int>?>() {
    override fun createIntent(context: Context, input: Uri?): Intent = OpenBookTree.createIntent(context, input)
        .apply { flags = flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION.inv() }

    override fun parseResult(resultCode: Int, intent: Intent?) = OpenBookTree.parseResult(resultCode, intent)
}

private object ImportBackup : ActivityResultContracts.OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}
private object ExportBackup : ActivityResultContracts.CreateDocument("application/octet-stream") {
    override fun createIntent(context: Context, input: String): Intent =
        super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

@Composable
internal fun BackupPage(model: BackupModel, close: () -> Unit) {
    val open = rememberLauncherForActivityResult(ImportBackup) { it?.let(model::inspect) }
    val save = rememberLauncherForActivityResult(ExportBackup) { it?.let(model::export) }
    val tree = rememberLauncherForActivityResult(ReadBookTree) { grant -> grant?.let { model.associate(it.first, it.second) } }
    AlertDialog(
        onDismissRequest = { if (!model.busy) close() },
        title = { Text(stringResource(R.string.backup_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val explanationColor = MaterialTheme.colorScheme.onSurfaceVariant
                val explanationStyle = MaterialTheme.typography.bodySmall
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.backup_included_title), style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(R.string.backup_included), color = explanationColor, style = explanationStyle)
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.backup_excluded_title), style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(R.string.backup_excluded), color = explanationColor, style = explanationStyle)
                }
                Text(stringResource(R.string.backup_storage_notice), color = explanationColor, style = explanationStyle)
                TextButton(onClick = {
                    val time = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("uuuuMMdd-HHmmss"))
                    save.launch("ZReader-$time.zreader")
                }, enabled = !model.busy) { Text(stringResource(R.string.backup_export)) }
                TextButton(onClick = { open.launch(arrayOf("*/*")) }, enabled = !model.busy) {
                    Text(stringResource(R.string.backup_restore))
                }
                TextButton(onClick = { tree.launch(null) }, enabled = !model.busy) {
                    Text(stringResource(R.string.backup_associate))
                }
                if (model.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                model.result?.let { Text(stringResource(R.string.backup_association_result, it.linked, it.remaining, it.ambiguous, it.unreadable)) }
                model.message?.let { Text(it) }
            }
        },
        confirmButton = {
            if (model.busy && !model.committing) TextButton(onClick = model::cancel) { Text(stringResource(R.string.cancel)) }
            else TextButton(onClick = close, enabled = !model.busy) { Text(stringResource(R.string.close)) }
        }
    )
    if (model.overwriteTarget != null) {
        AlertDialog(
            onDismissRequest = model::dismissOverwrite,
            title = { Text(stringResource(R.string.backup_export_replace)) },
            text = { Text(stringResource(R.string.backup_export_replace_notice)) },
            confirmButton = {
                TextButton(onClick = model::confirmOverwrite) { Text(stringResource(R.string.backup_export_replace)) }
            },
            dismissButton = {
                TextButton(onClick = model::dismissOverwrite) { Text(stringResource(R.string.cancel)) }
            }
        )
    }
    model.preview?.let { preview ->
        var trusted by remember(preview.archiveSha) { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = model::dismissPreview,
            title = { Text(stringResource(R.string.backup_preview)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.backup_preview_counts, preview.plan.newBooks.size,
                        preview.bookCount - preview.plan.newBooks.size - preview.plan.conflicts.keys.count { it != "globalChapterRules" },
                        preview.bookmarkCount, preview.plan.pending))
                    Text(stringResource(if (preview.plan.settingsChanged) R.string.backup_settings_replace else R.string.backup_settings_same))
                    if (preview.plan.ambiguous.isNotEmpty()) Text(stringResource(R.string.backup_ambiguous, preview.plan.ambiguous.size))
                    if (preview.plan.conflicts.isNotEmpty()) Text(stringResource(R.string.backup_conflicts, preview.plan.conflicts.size),
                        color = MaterialTheme.colorScheme.error)
                    if (preview.importedRuleCount > 0) {
                        Row {
                            Checkbox(checked = trusted, onCheckedChange = { trusted = it })
                            Text(stringResource(R.string.backup_trust_rules), Modifier.padding(top = 12.dp))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { model.restore(trusted) }, enabled = preview.plan.conflicts.isEmpty() &&
                    (preview.importedRuleCount == 0 || trusted)) { Text(stringResource(R.string.backup_restore)) }
            },
            dismissButton = { TextButton(onClick = model::dismissPreview) { Text(stringResource(R.string.cancel)) } }
        )
    }
}
