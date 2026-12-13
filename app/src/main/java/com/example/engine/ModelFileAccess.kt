package com.example.engine

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.system.Os
import android.system.OsConstants
import java.io.File

object ModelFileAccess {

    fun isContentUri(pathOrUri: String): Boolean =
        pathOrUri.startsWith("content://", ignoreCase = true)

    fun isAccessible(context: Context, pathOrUri: String): Boolean {
        if (pathOrUri.isBlank()) return false
        if (!isContentUri(pathOrUri)) {
            return File(pathOrUri).let { it.exists() && it.length() > 0L }
        }
        return runCatching {
            val uri = Uri.parse(pathOrUri)
            context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                val size = if (pfd.statSize >= 0L) {
                    pfd.statSize
                } else {
                    runCatching { Os.lseek(pfd.fileDescriptor, 0L, OsConstants.SEEK_END) }.getOrDefault(-1L)
                }
                size > 0L
            } ?: false
        }.getOrDefault(false)
    }

    fun resolveSizeBytes(context: Context, uri: Uri): Long {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (idx >= 0 && !cursor.isNull(idx)) {
                        val sz = cursor.getLong(idx)
                        if (sz > 0L) return sz
                    }
                }
            }
        }
        return runCatching {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                if (pfd.statSize > 0L) {
                    pfd.statSize
                } else {
                    Os.lseek(pfd.fileDescriptor, 0L, OsConstants.SEEK_END)
                }
            } ?: -1L
        }.getOrDefault(-1L)
    }
}
