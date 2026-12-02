package com.trile.rar.core

import android.content.Context
import android.net.Uri
import com.github.junrar.Archive
import com.github.junrar.exception.UnsupportedRarV5Exception
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.exception.ZipException
import org.apache.commons.compress.PasswordRequiredException as SevenZPasswordException
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream

class ArchivePasswordRequiredException(val wrongPassword: Boolean = false) :
    Exception(if (wrongPassword) "Mật khẩu giải nén không đúng." else "Tệp nén có đặt mật khẩu.")

data class ExtractProgress(
    val extractedFiles: Int,
    val totalFiles: Int,
    val currentEntryName: String
)

data class ExtractResult(
    val destFolder: File,
    val fileCount: Int,
    val elapsedMs: Long
)

/**
 * High-performance streaming archive extractor for .zip, .rar, and .7z.
 * - Uses 64KB buffered I/O to maximize flash write throughput.
 * - Protects against Zip-Slip path traversal.
 * - Throttles progress callbacks (~80ms) so UI stays 60fps even with thousands of files.
 */
object ArchiveExtractor {

    private const val IO_BUFFER_SIZE = 65536

    fun extract(
        context: Context,
        uri: Uri,
        source: ResolvedArchiveSource,
        password: String? = null,
        onProgress: (ExtractProgress) -> Unit
    ): ExtractResult {
        val startTime = System.currentTimeMillis()
        var tempCopy: File? = null

        try {
            val archiveFile = if (source.directFile != null && source.directFile.canRead()) {
                source.directFile
            } else {
                val tmp = File(context.cacheDir, "extract_tmp_${System.currentTimeMillis()}_${source.displayName.replace(Regex("[^\w.\-]"), "_")}")
                context.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(tmp).use { output ->
                        val buf = ByteArray(IO_BUFFER_SIZE)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                        }
                    }
                } ?: throw IllegalStateException("Không thể đọc tệp nén từ vị trí đã chọn.")
                tempCopy = tmp
                tmp
            }

            val destDir = File(source.targetParentDir, source.baseName)
            if (!destDir.exists() && !destDir.mkdirs()) {
                throw IllegalStateException("Không thể tạo thư mục đích: ${destDir.absolutePath}. Hãy cấp quyền truy cập tất cả tệp.")
            }

            val lower = source.displayName.lowercase()
            val count = when {
                lower.endsWith(".zip") -> extractZip(archiveFile, destDir, password, onProgress)
                lower.endsWith(".7z") -> extract7z(archiveFile, destDir, password, onProgress)
                lower.endsWith(".rar") -> extractRar(archiveFile, destDir, password, onProgress)
                else -> detectByMagicAndExtract(archiveFile, destDir, password, onProgress)
            }

            return ExtractResult(
                destFolder = destDir,
                fileCount = count,
                elapsedMs = (System.currentTimeMillis() - startTime).coerceAtLeast(1L)
            )
        } finally {
            runCatching { tempCopy?.delete() }
        }
    }

    private fun detectByMagicAndExtract(
        file: File,
        destDir: File,
        password: String?,
        onProgress: (ExtractProgress) -> Unit
    ): Int {
        val head = ByteArray(8)
        file.inputStream().use { it.read(head) }
        return when {
            head[0] == 0x50.toByte() && head[1] == 0x4B.toByte() -> extractZip(file, destDir, password, onProgress)
            head[0] == 0x37.toByte() && head[1] == 0x7A.toByte() -> extract7z(file, destDir, password, onProgress)
            head[0] == 0x52.toByte() && head[1] == 0x61.toByte() && head[2] == 0x72.toByte() -> extractRar(file, destDir, password, onProgress)
            else -> throw IllegalArgumentException("Định dạng tệp nén chưa được hỗ trợ (chỉ hỗ trợ .zip, .rar, .7z).")
        }
    }

    private fun safeTargetFile(destDir: File, entryName: String): File {
        val cleanName = entryName.replace('\', '/').trimStart('/')
        val outFile = File(destDir, cleanName)
        val canonicalDest = destDir.canonicalPath
        val canonicalOut = outFile.canonicalPath
        if (canonicalOut != canonicalDest && !canonicalOut.startsWith("$canonicalDest${File.separator}")) {
            throw SecurityException("Đường dẫn tệp không hợp lệ trong kho nén: $entryName")
        }
        return outFile
    }

    private fun extractZip(
        file: File,
        destDir: File,
        password: String?,
        onProgress: (ExtractProgress) -> Unit
    ): Int {
        val zipFile = if (password != null) ZipFile(file, password.toCharArray()) else ZipFile(file)
        if (zipFile.isEncrypted && password == null) {
            throw ArchivePasswordRequiredException(wrongPassword = false)
        }
        val headers = try {
            zipFile.fileHeaders
        } catch (e: ZipException) {
            if (e.type == ZipException.Type.WRONG_PASSWORD) {
                throw ArchivePasswordRequiredException(wrongPassword = true)
            }
            throw e
        }

        val total = headers.count { !it.isDirectory }.coerceAtLeast(1)
        var done = 0
        var lastEmit = 0L
        val buf = ByteArray(IO_BUFFER_SIZE)

        for (header in headers) {
            val outFile = safeTargetFile(destDir, header.fileName)
            if (header.isDirectory) {
                outFile.mkdirs()
                continue
            }
            outFile.parentFile?.mkdirs()
            try {
                zipFile.getInputStream(header).use { input ->
                    BufferedOutputStream(FileOutputStream(outFile), IO_BUFFER_SIZE).use { output ->
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                        }
                    }
                }
            } catch (ze: ZipException) {
                if (ze.type == ZipException.Type.WRONG_PASSWORD) {
                    throw ArchivePasswordRequiredException(wrongPassword = true)
                }
                throw ze
            }
            done++
            val now = System.currentTimeMillis()
            if (now - lastEmit >= 80L || done == total) {
                lastEmit = now
                onProgress(ExtractProgress(done, total, header.fileName))
            }
        }
        return done
    }

    private fun extract7z(
        file: File,
        destDir: File,
        password: String?,
        onProgress: (ExtractProgress) -> Unit
    ): Int {
        val sevenZ = try {
            val builder = SevenZFile.builder().setFile(file)
            if (password != null) builder.setPassword(password.toCharArray())
            builder.get()
        } catch (pw: SevenZPasswordException) {
            throw ArchivePasswordRequiredException(wrongPassword = password != null)
        } catch (e: Exception) {
            if (e.message?.contains("password", ignoreCase = true) == true) {
                throw ArchivePasswordRequiredException(wrongPassword = password != null)
            }
            throw e
        }

        sevenZ.use { archive ->
            var done = 0
            var lastEmit = 0L
            val buf = ByteArray(IO_BUFFER_SIZE)
            while (true) {
                val entry = archive.nextEntry ?: break
                val outFile = safeTargetFile(destDir, entry.name)
                if (entry.isDirectory) {
                    outFile.mkdirs()
                    continue
                }
                outFile.parentFile?.mkdirs()
                try {
                    BufferedOutputStream(FileOutputStream(outFile), IO_BUFFER_SIZE).use { output ->
                        while (true) {
                            val n = archive.read(buf)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                        }
                    }
                } catch (e: Exception) {
                    if (e is SevenZPasswordException || e.message?.contains("password", ignoreCase = true) == true) {
                        throw ArchivePasswordRequiredException(wrongPassword = true)
                    }
                    throw e
                }
                done++
                val now = System.currentTimeMillis()
                if (now - lastEmit >= 80L) {
                    lastEmit = now
                    onProgress(ExtractProgress(done, 0, entry.name))
                }
            }
            return done
        }
    }

    private fun extractRar(
        file: File,
        destDir: File,
        password: String?,
        onProgress: (ExtractProgress) -> Unit
    ): Int {
        val archive = try {
            if (password != null) Archive(file, null, password) else Archive(file)
        } catch (v5: UnsupportedRarV5Exception) {
            throw IllegalStateException("Tệp RAR này dùng chuẩn RAR5 mới. Phiên bản hiện tại hỗ trợ RAR4, ZIP và 7Z.")
        } catch (e: Exception) {
            if (e.message?.contains("encrypted", ignoreCase = true) == true ||
                e.message?.contains("password", ignoreCase = true) == true
            ) {
                throw ArchivePasswordRequiredException(wrongPassword = password != null)
            }
            throw e
        }

        archive.use { rar ->
            if (rar.isEncrypted && password == null) {
                throw ArchivePasswordRequiredException(wrongPassword = false)
            }
            val headers = rar.fileHeaders
            val total = headers.count { !it.isDirectory }.coerceAtLeast(1)
            var done = 0
            var lastEmit = 0L

            for (fh in headers) {
                val rawName = fh.fileName.ifBlank { continue }
                val outFile = safeTargetFile(destDir, rawName)
                if (fh.isDirectory) {
                    outFile.mkdirs()
                    continue
                }
                outFile.parentFile?.mkdirs()
                BufferedOutputStream(FileOutputStream(outFile), IO_BUFFER_SIZE).use { output ->
                    rar.extractFile(fh, output)
                }
                done++
                val now = System.currentTimeMillis()
                if (now - lastEmit >= 80L || done == total) {
                    lastEmit = now
                    onProgress(ExtractProgress(done, total, rawName))
                }
            }
            return done
        }
    }
}
