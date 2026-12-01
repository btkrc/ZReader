/*
 * Project: ZReader
 * Copyright (C) 2026 Zekalryn
 * Author: Zekalryn
 * Website: https://read.zkryn.com
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.zkryn.reader.data

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.zkryn.reader.R
import com.zkryn.reader.UserMessage
import java.io.IOException

internal val safRead = Intent.FLAG_GRANT_READ_URI_PERMISSION
internal val safWrite = Intent.FLAG_GRANT_WRITE_URI_PERMISSION

internal data class SafBookId(val authority: String, val document: String)

internal fun safBookId(uri: Uri): SafBookId? {
    if (uri.scheme != ContentResolver.SCHEME_CONTENT) return null
    val authority = uri.authority ?: return null
    val path = uri.pathSegments
    if (!(path.size == 2 && path[0] == "document") &&
        !(path.size == 4 && path[0] == "tree" && path[2] == "document")) return null
    return SafBookId(authority, DocumentsContract.getDocumentId(uri))
}

internal fun isBookTree(uri: Uri): Boolean {
    val path = uri.pathSegments
    return uri.scheme == ContentResolver.SCHEME_CONTENT && !uri.authority.isNullOrEmpty() &&
        path.size == 2 && path[0] == "tree"
}

internal fun Context.safDocumentUri(uri: Uri): Uri? {
    if (safBookId(uri) != null) return uri
    if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority != MediaStore.AUTHORITY) return null
    return try {
        MediaStore.getDocumentUri(this, uri)?.takeIf { safBookId(it) != null }
    } catch (_: SecurityException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}

/** 对直接文档 URI 和树下文档 URI 使用同一个提供方文档身份，由提供方校验树的实际子孙关系。 */
internal class SafBookGrants(private val resolver: ContentResolver) {
    private val grants = resolver.persistedUriPermissions

    fun candidates(uri: Uri, write: Boolean = false): Sequence<Uri> {
        val identity = safBookId(uri) ?: return grants.asSequence().filter {
            it.uri == uri && it.isReadPermission && (!write || it.isWritePermission)
        }.map { it.uri }
        return grants.asSequence().filter {
            it.isReadPermission && (!write || it.isWritePermission) && it.uri.authority == identity.authority
        }.mapNotNull { grant ->
            when {
                safBookId(grant.uri) == identity -> grant.uri
                isBookTree(grant.uri) -> DocumentsContract.buildDocumentUriUsingTree(grant.uri, identity.document)
                else -> null
            }
        }.sortedBy { it != uri }.distinct()
    }

    fun openable(uri: Uri, write: Boolean = false): Uri? {
        for (candidate in candidates(uri, write)) {
            try {
                resolver.openFileDescriptor(candidate, "r")?.use { return candidate }
            } catch (_: SecurityException) {
                // 同一提供方可能有多个独立授权的目录。
            } catch (_: java.io.FileNotFoundException) {
                // 文档可能不在这一棵授权目录下。
            } catch (_: IllegalArgumentException) {
                // 提供方可能已撤销该文档。
            }
        }
        return null
    }
}

internal fun Context.bookReadUri(uri: Uri?): Uri {
    if (uri == null) throw UserMessage(R.string.source_unavailable)
    if (uri.scheme == ContentResolver.SCHEME_FILE) return uri
    val grants = SafBookGrants(contentResolver)
    val document = safDocumentUri(uri) ?: uri
    val candidates = grants.candidates(document).take(2).toList()
    if (candidates.size == 1 && candidates.single() == document) return document
    return grants.openable(document) ?: uri.takeIf { document != uri && grants.openable(uri) != null }
        ?: throw UserMessage(R.string.source_permission_lost)
}
