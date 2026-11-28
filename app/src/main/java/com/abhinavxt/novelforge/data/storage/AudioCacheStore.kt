package com.abhinavxt.novelforge.data.storage

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * Disk-backed audio cache under `<cacheDir>/audio_cache/` with an LRU byte cap.
 * Excluded from backups/sync by living under cacheDir.
 */
class AudioCacheStore(
    private val cacheRoot: File,
    private val maxBytes: Long = DEFAULT_MAX_BYTES
) {
    fun fileFor(novelId: String, chapterId: String, segmentKey: String, extension: String = "wav"): File {
        val safeExt = extension.trimStart('.').ifBlank { "wav" }
        val safeKey = DiskChapterStorage.shortHash(segmentKey)
        return File(
            cacheRoot,
            "${DiskChapterStorage.shortHash(novelId)}/${DiskChapterStorage.shortHash(chapterId)}/$safeKey.$safeExt"
        )
    }

    fun get(novelId: String, chapterId: String, segmentKey: String, extension: String = "wav"): File? {
        val file = fileFor(novelId, chapterId, segmentKey, extension)
        if (!file.isFile) return null
        file.setLastModified(System.currentTimeMillis())
        return file
    }

    fun put(
        novelId: String,
        chapterId: String,
        segmentKey: String,
        bytes: ByteArray,
        extension: String = "wav"
    ): File {
        val target = fileFor(novelId, chapterId, segmentKey, extension)
        val parent = target.parentFile ?: throw IOException("No parent directory for audio cache file")
        if (!parent.exists() && !parent.mkdirs() && !parent.exists()) {
            throw IOException("Failed to create audio cache directory: ${parent.absolutePath}")
        }
        val tmp = File(parent, "${target.name}.tmp.${UUID.randomUUID().toString().take(8)}")
        try {
            FileOutputStream(tmp).use { it.write(bytes) }
            try {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
        enforceLimit()
        return target
    }

    fun totalBytes(): Long {
        if (!cacheRoot.exists()) return 0L
        return cacheRoot.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    /** Evicts least-recently-used files until total size is <= [maxBytes]. */
    fun enforceLimit(): Int {
        if (!cacheRoot.exists()) return 0
        val files = cacheRoot.walkTopDown()
            .filter { it.isFile }
            .sortedBy { it.lastModified() }
            .toList()
        var current = files.sumOf { it.length() }
        var evicted = 0
        for (file in files) {
            if (current <= maxBytes) break
            val len = file.length()
            if (file.delete()) {
                current -= len
                evicted++
            }
        }
        return evicted
    }

    fun deleteNovelCache(novelId: String): Boolean {
        val dir = File(cacheRoot, DiskChapterStorage.shortHash(novelId))
        return if (dir.exists()) dir.deleteRecursively() else false
    }

    fun clearAll(): Boolean {
        return if (cacheRoot.exists()) cacheRoot.deleteRecursively() else true
    }

    companion object {
        const val DIR_NAME = "audio_cache"
        const val DEFAULT_MAX_BYTES = 200L * 1024L * 1024L // 200 MB
    }
}
