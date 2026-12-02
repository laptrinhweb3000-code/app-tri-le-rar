package com.trile.rar.core

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import java.io.File

data class ResolvedArchiveSource(
    val displayName: String,
    val baseName: String,
    val directFile: File?,
    val targetParentDir: File
)

/**
 * Resolves the exact on-disk parent directory of a tapped archive URI across
 * Samsung My Files, Google Files, Android DocumentsUI, and file:// URIs so
 * extraction lands directly in the exact folder the user is browsing.
 */
object PathResolver {

    fun resolve(context: Context, uri: Uri): ResolvedArchiveSource {
        val displayName = resolveDisplayName(context, uri)
        val baseName = stripArchiveExtension(displayName)
        val directFile = tryResolveRealFile(context, uri)

        val fallbackDownload = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val parentDir = when {
            directFile?.parentFile != null && directFile.parentFile!!.exists() -> directFile.parentFile!!
            else -> tryInferParentDirFromUriPath(uri) ?: fallbackDownload
        }
        return ResolvedArchiveSource(displayName, baseName, directFile, parentDir)
    }

    fun resolveDisplayName(context: Context, uri: Uri): String {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val name = c.getString(idx)
                        if (!name.isNullOrBlank()) return name
                    }
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':') ?: "Archive.zip"
    }

    fun stripArchiveExtension(fileName: String): String {
        val lower = fileName.lowercase()
        val stripped = when {
            lower.endsWith(".zip") -> fileName.dropLast(4)
            lower.endsWith(".rar") -> fileName.dropLast(4)
            lower.endsWith(".7z") -> fileName.dropLast(3)
            else -> fileName.substringBeforeLast('.')
        }
        return stripped.trim().ifBlank { "GiaiNen" }
    }

    private fun tryResolveRealFile(context: Context, uri: Uri): File? {
        if (uri.scheme == "file") {
            val f = uri.path?.let { File(it) }
            if (f != null && f.exists()) return f
        }

        // 1. Android DocumentsProvider (primary:Download/xxx.zip)
        if (DocumentsContract.isDocumentUri(context, uri)) {
            val authority = uri.authority ?: ""
            if (authority == "com.android.externalstorage.documents") {
                val docId = DocumentsContract.getDocumentId(uri)
                val parts = docId.split(":")
                if (parts.size >= 2) {
                    val type = parts[0]
                    val relPath = parts.drop(1).joinToString(":")
                    val base = if (type.equals("primary", ignoreCase = true)) {
                        Environment.getExternalStorageDirectory()
                    } else {
                        File("/storage/$type")
                    }
                    val f = File(base, relPath)
                    if (f.exists()) return f
                }
            }
        }

        // 2. MediaStore _data column
        runCatching {
            context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(MediaStore.MediaColumns.DATA)
                    if (idx >= 0) {
                        val p = c.getString(idx)
                        if (!p.isNullOrBlank()) {
                            val f = File(p)
                            if (f.exists()) return f
                        }
                    }
                }
            }
        }

        // 3. Common FileProvider paths (Samsung My Files, Xiaomi, Oppo, Google Files)
        val rawPath = Uri.decode(uri.path ?: return null)
        val extRoot = Environment.getExternalStorageDirectory().absolutePath
        val candidates = listOf(
            rawPath,
            rawPath.replaceFirst(Regex("^/external_files"), extRoot),
            rawPath.replaceFirst(Regex("^/root"), ""),
            rawPath.replaceFirst(Regex("^/storage_root"), ""),
            rawPath.replaceFirst(Regex("^/my_files"), extRoot)
        )
        for (cand in candidates) {
            val idx = cand.indexOf("/storage/")
            val normalized = if (idx >= 0) cand.substring(idx) else cand
            val f = File(normalized)
            if (f.exists() && f.isFile) return f
        }
        return null
    }

    private fun tryInferParentDirFromUriPath(uri: Uri): File? {
        val rawPath = Uri.decode(uri.path ?: return null)
        val idx = rawPath.indexOf("/storage/")
        if (idx >= 0) {
            val parent = File(rawPath.substring(idx)).parentFile
            if (parent != null && parent.exists() && parent.isDirectory) return parent
        }
        return null
    }
}
