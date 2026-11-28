package com.abhinavxt.novelforge.data.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DiskChapterStorageTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `writes gzipped txt_gz file atomically and verifies sha256 on uncompressed utf8`() {
        val root = tempFolder.newFolder("chapter_store")
        val disk = DiskChapterStorage(root)
        val text = "Chương 1: Khởi đầu\n\n第一章 韩立踏入修仙之路。"

        val res = disk.writeAtomic("novel_1", "ch_1", "v_orig", text)

        assertTrue(res.relativePath.endsWith(".txt.gz"))
        assertEquals(text.length, res.charCount)
        assertEquals(text, disk.read(res.relativePath))
        assertTrue(disk.verifySha256(res.relativePath, res.sha256))
        assertFalse(disk.verifySha256(res.relativePath, "0".repeat(64)))

        // Confirm file on disk has GZIP magic header (0x1F 0x8B)
        val rawFile = File(root, res.relativePath)
        val bytes = rawFile.readBytes()
        assertTrue(bytes.size >= 2)
        assertEquals(0x1f.toByte(), bytes[0])
        assertEquals(0x8b.toByte(), bytes[1])
    }

    @Test
    fun `sweeps stale temp and orphan files while keeping referenced and fresh files`() {
        val root = tempFolder.newFolder("chapter_store_sweep")
        val disk = DiskChapterStorage(root)

        val kept = disk.writeAtomic("n1", "c1", "v1", "Kept content")
        val orphan = disk.writeAtomic("n1", "c1", "v_orphan", "Orphan content")

        val staleTmp = File(File(root, kept.relativePath).parentFile, "v2.txt.gz.tmp.abcd1234")
        staleTmp.writeText("partial write")
        val freshTmp = File(File(root, kept.relativePath).parentFile, "v3.txt.gz.tmp.efgh5678")
        freshTmp.writeText("in flight write")

        val now = System.currentTimeMillis()
        val oldTime = now - 60 * 60 * 1000L
        File(root, orphan.relativePath).setLastModified(oldTime)
        staleTmp.setLastModified(oldTime)
        freshTmp.setLastModified(now)

        val summary = disk.sweepStaleAndOrphans(
            referencedRelativePaths = setOf(kept.relativePath),
            nowMs = now,
            gracePeriodMs = 10 * 60 * 1000L
        )

        assertEquals(1, summary.deletedTempFiles)
        assertEquals(1, summary.deletedOrphanFiles)
        assertTrue(disk.exists(kept.relativePath))
        assertFalse(disk.exists(orphan.relativePath))
        assertFalse(staleTmp.exists())
        assertTrue(freshTmp.exists())
    }

    @Test
    fun `audio cache enforces lru byte cap`() {
        val root = tempFolder.newFolder("audio_cache")
        val cache = AudioCacheStore(root, maxBytes = 100L)

        val f1 = cache.put("n1", "c1", "seg1", ByteArray(40) { 1 })
        f1.setLastModified(1000L)
        val f2 = cache.put("n1", "c1", "seg2", ByteArray(40) { 2 })
        f2.setLastModified(2000L)
        val f3 = cache.put("n1", "c1", "seg3", ByteArray(40) { 3 })
        f3.setLastModified(3000L)

        assertTrue(cache.totalBytes() <= 100L)
        assertNull(cache.get("n1", "c1", "seg1"))
        assertNotNull(cache.get("n1", "c1", "seg2"))
        assertNotNull(cache.get("n1", "c1", "seg3"))
    }
}
