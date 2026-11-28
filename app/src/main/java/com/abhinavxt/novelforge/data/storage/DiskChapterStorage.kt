package com.abhinavxt.novelforge.data.storage

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Encapsulates on-disk storage of chapter version text as `.txt.gz` files.
 *
 * Callers never interact with compression or raw paths directly — all files
 * live under `<rootDir>/<sha256(novelId).take(16)>/<sha256(chapterId).take(16)>/<versionId>.txt.gz`.
 * Writes are atomic: write to `.tmp.<uuid8>` -> flush + fsync -> atomic rename.
 */
class DiskChapterStorage(
    private val rootDir: File
) {
    data class WriteResult(
        val relativePath: String,
        val sha256: String,
        val charCount: Int,
        val compressedBytes: Long
    )

    data class SweepSummary(
        val deletedTempFiles: Int,
        val deletedOrphanFiles: Int
    )

    fun relativePathFor(novelId: String, chapterId: String, versionId: String): String {
        val safeVersion = sanitizeVersionId(versionId)
        return "${shortHash(novelId)}/${shortHash(chapterId)}/$safeVersion$FILE_EXT"
    }

    /**
     * Atomically writes [content] as UTF-8 GZIP to `<rootDir>/<relativePath>`.
     * Computes SHA-256 over the uncompressed UTF-8 bytes so integrity checks are
     * independent of gzip header/OS bytes.
     */
    fun writeAtomic(novelId: String, chapterId: String, versionId: String, content: String): WriteResult {
        val relativePath = relativePathFor(novelId, chapterId, versionId)
        val targetFile = resolveSafe(relativePath)
        val parent = targetFile.parentFile
            ?: throw IOException("No parent directory for $relativePath")
        if (!parent.exists() && !parent.mkdirs() && !parent.exists()) {
            throw IOException("Failed to create directory: ${parent.absolutePath}")
        }

        val utf8Bytes = content.toByteArray(Charsets.UTF_8)
        val sha256 = sha256Hex(utf8Bytes)
        val tmpFile = File(parent, "${targetFile.name}$TMP_MARKER${UUID.randomUUID().toString().take(8)}")

        try {
            FileOutputStream(tmpFile).use { fos ->
                val gzos = GZIPOutputStream(fos)
                gzos.write(utf8Bytes)
                gzos.finish()
                gzos.flush()
                fos.flush()
                fos.fd.sync()
                gzos.close()
            }
            moveAtomically(tmpFile, targetFile)
        } catch (e: Exception) {
            tmpFile.delete()
            throw e
        }

        return WriteResult(
            relativePath = relativePath,
            sha256 = sha256,
            charCount = content.length,
            compressedBytes = targetFile.length()
        )
    }

    /** Reads and decompresses a stored chapter version, or returns null if missing. */
    fun read(relativePath: String): String? {
        val file = resolveSafe(relativePath)
        if (!file.isFile) return null
        return FileInputStream(file).use { fis ->
            GZIPInputStream(fis).use { gzis ->
                gzis.readBytes().toString(Charsets.UTF_8)
            }
        }
    }

    fun exists(relativePath: String): Boolean = resolveSafe(relativePath).isFile

    /**
     * Reads [relativePath], computes SHA-256 over its uncompressed UTF-8 bytes,
     * and returns true iff it matches [expectedSha256].
     */
    fun verifySha256(relativePath: String, expectedSha256: String): Boolean {
        val content = runCatching { read(relativePath) }.getOrNull() ?: return false
        return sha256Hex(content.toByteArray(Charsets.UTF_8)).equals(expectedSha256, ignoreCase = true)
    }

    fun deleteFile(relativePath: String): Boolean {
        val file = resolveSafe(relativePath)
        if (!file.exists()) return false
        val deleted = file.delete()
        pruneEmptyParents(file.parentFile)
        return deleted
    }

    fun deleteNovelDir(novelId: String): Boolean {
        val novelDir = File(rootDir, shortHash(novelId))
        if (!novelDir.exists()) return false
        return novelDir.deleteRecursively()
    }

    /** Deletes the entire chapter store directory (used by rollback). */
    fun clearAll(): Boolean {
        if (!rootDir.exists()) return true
        return rootDir.deleteRecursively()
    }

    /**
     * Cleans stale `.tmp.*` files left behind by a crash and sweeps orphan `.txt.gz`
     * files not present in [referencedRelativePaths] that are older than [gracePeriodMs].
     */
    fun sweepStaleAndOrphans(
        referencedRelativePaths: Set<String>,
        nowMs: Long = System.currentTimeMillis(),
        gracePeriodMs: Long = DEFAULT_GRACE_PERIOD_MS
    ): SweepSummary {
        if (!rootDir.exists()) return SweepSummary(0, 0)
        val normalizedRefs = referencedRelativePaths.map { it.replace('\\', '/') }.toHashSet()
        var deletedTemps = 0
        var deletedOrphans = 0

        val rootCanonical = rootDir.canonicalFile
        rootCanonical.walkBottomUp().forEach { file ->
            if (file == rootCanonical) return@forEach
            if (file.isDirectory) {
                if (file.list()?.isEmpty() == true) file.delete()
                return@forEach
            }
            val ageMs = nowMs - file.lastModified()
            if (ageMs < gracePeriodMs) return@forEach

            if (file.name.contains(TMP_MARKER)) {
                if (file.delete()) deletedTemps++
            } else if (file.name.endsWith(FILE_EXT)) {
                val rel = file.relativeTo(rootCanonical).path.replace('\\', '/')
                if (rel !in normalizedRefs) {
                    if (file.delete()) deletedOrphans++
                }
            }
        }
        return SweepSummary(deletedTemps, deletedOrphans)
    }

    private fun resolveSafe(relativePath: String): File {
        val normalized = relativePath.replace('\\', '/').trimStart('/')
        require(!normalized.contains("..")) { "Invalid relative path: $relativePath" }
        return File(rootDir, normalized)
    }

    private fun pruneEmptyParents(dir: File?) {
        var current = dir
        val rootCanonical = runCatching { rootDir.canonicalFile }.getOrNull() ?: return
        while (current != null && current.canonicalFile != rootCanonical) {
            if (current.isDirectory && current.list()?.isEmpty() == true) {
                current.delete()
                current = current.parentFile
            } else {
                break
            }
        }
    }

    private fun moveAtomically(src: File, dst: File) {
        try {
            Files.move(
                src.toPath(),
                dst.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(src.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (_: UnsupportedOperationException) {
            if (dst.exists()) dst.delete()
            if (!src.renameTo(dst)) {
                throw IOException("Failed to rename ${src.absolutePath} to ${dst.absolutePath}")
            }
        }
    }

    companion object {
        const val DIR_NAME = "chapter_store"
        const val FILE_EXT = ".txt.gz"
        const val TMP_MARKER = ".tmp."
        const val DEFAULT_GRACE_PERIOD_MS = 10 * 60 * 1000L

        fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            val sb = StringBuilder(digest.size * 2)
            for (b in digest) {
                sb.append(HEX_CHARS[(b.toInt() ushr 4) and 0x0F])
                sb.append(HEX_CHARS[b.toInt() and 0x0F])
            }
            return sb.toString()
        }

        fun sha256Hex(text: String): String = sha256Hex(text.toByteArray(Charsets.UTF_8))

        fun shortHash(input: String): String = sha256Hex(input).take(16)

        private fun sanitizeVersionId(versionId: String): String =
            versionId.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "v" }

        private val HEX_CHARS = "0123456789abcdef".toCharArray()
    }
}
