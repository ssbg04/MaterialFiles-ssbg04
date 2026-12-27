/*
 * Copyright (c) 2026 Filetalino
 */

package me.zhanghai.android.files

import me.zhanghai.android.files.localshare.LocalShareAccess
import me.zhanghai.android.files.localshare.LocalShareLink
import me.zhanghai.android.files.localshare.LocalShareRequestHandler
import me.zhanghai.android.files.localshare.LocalShareRole
import me.zhanghai.android.files.localshare.LocalShareStore
import me.zhanghai.android.files.localshare.QrCodeGenerator
import me.zhanghai.android.files.localshare.SimpleHttpRequest
import me.zhanghai.android.files.recyclebin.RecycleBinStore
import me.zhanghai.android.files.storage.analyzer.StorageAnalyzerEngine
import me.zhanghai.android.files.vault.SafeVaultStore
import me.zhanghai.android.files.viewer.text.MarkdownRenderer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.crypto.KeyGenerator

class FiletalinoImprovementsTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun qrCodeGenerator_encodesUrlWithValidFinderPatterns() {
        val matrix = QrCodeGenerator.encodeToMatrix("https://filetalino.ssbg.cc.cd/s/abc123XYZ789")
        assertTrue(matrix.size >= 29)
        assertEquals(matrix.size, matrix[0].size)
        // Top-left, top-right, bottom-left 7x7 finder corners & centers must be dark
        assertTrue(matrix[0][0])
        assertTrue(matrix[3][3])
        assertTrue(matrix[0][matrix.size - 1])
        assertTrue(matrix[matrix.size - 1][0])
    }

    @Test
    fun folderZipAndBurnAfterOneDownload() {
        val storeDir = tempFolder.newFolder("share_store")
        val sharedDir = tempFolder.newFolder("bundle")
        File(sharedDir, "a.txt").writeText("hello zip")
        val store = LocalShareStore(storeDir)
        store.upsert(
            LocalShareLink(
                token = "burn123456789",
                hostKey = "hostkey123456789",
                targetPath = sharedDir.absolutePath,
                displayName = "bundle",
                isDirectory = true,
                role = LocalShareRole.VIEWER,
                access = LocalShareAccess.ANYONE_WITH_LINK,
                pin = "111111",
                expiresAtMillis = 0L,
                createdAtMillis = 1000L,
                publicRelayEnabled = true,
                maxDownloads = 1
            )
        )
        val handler = LocalShareRequestHandler(store)

        val zipResp = handler.handle(SimpleHttpRequest("GET", "/s/burn123456789/zip", "", emptyMap(), ByteArray(0)))
        assertEquals(200, zipResp.status)
        assertNotNull(zipResp.bodyFile)
        assertTrue(zipResp.bodyFile!!.length() > 20L)

        // Second request must return 410 Gone because maxDownloads = 1 was consumed
        val afterBurn = handler.handle(SimpleHttpRequest("GET", "/s/burn123456789", "", emptyMap(), ByteArray(0)))
        assertEquals(410, afterBurn.status)
    }

    @Test
    fun safeVaultStore_encryptsAndRestoresRoundTrip() {
        val vaultDir = tempFolder.newFolder("vault")
        val workDir = tempFolder.newFolder("work")
        val secretFile = File(workDir, "passport.txt")
        val originalBytes = "Top-secret biometric payload 2026".toByteArray(Charsets.UTF_8)
        secretFile.writeBytes(originalBytes)

        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val vault = SafeVaultStore(vaultDir) { key }

        val entry = vault.lockFile(secretFile)
        assertNotNull(entry)
        assertFalse(secretFile.exists())
        assertEquals(1, vault.listEntries().size)

        val restored = vault.restoreFile(entry!!)
        assertNotNull(restored)
        assertTrue(restored!!.exists())
        assertArrayEquals(originalBytes, restored.readBytes())
        assertEquals(0, vault.listEntries().size)
    }

    @Test
    fun storageAnalyzer_detectsDuplicatesAndCategories() {
        val root = tempFolder.newFolder("storage")
        val payload = ByteArray(8192) { (it % 97).toByte() }
        File(root, "clip1.mp4").writeBytes(payload)
        File(root, "clip1_copy.mp4").writeBytes(payload)
        File(root, "unique.pdf").writeBytes(ByteArray(5000) { 7 })

        val report = StorageAnalyzerEngine.analyze(root, largeFileThresholdBytes = 8000L)
        assertEquals(1, report.duplicates.size)
        assertEquals(2, report.duplicates[0].files.size)
        assertEquals(2, report.largeFiles.size)
    }

    @Test
    fun recycleBin_purgesExpiredItemsOnly() {
        val binDir = tempFolder.newFolder("bin")
        val srcDir = tempFolder.newFolder("src")
        val f1 = File(srcDir, "old.txt").apply { writeText("old") }
        val store = RecycleBinStore(binDir)
        val item = store.moveFileToTrash(f1)!!
        val purgedNone = store.purgeOlderThan(maxAgeMillis = 60_000L, nowMillis = item.deletedAtMillis + 10_000L)
        assertEquals(0, purgedNone)
        val purgedOne = store.purgeOlderThan(maxAgeMillis = 60_000L, nowMillis = item.deletedAtMillis + 70_000L)
        assertEquals(1, purgedOne)
        assertEquals(0, store.listItems().size)
    }

    @Test
    fun markdownRenderer_escapesHtmlAndRendersHeadings() {
        val html = MarkdownRenderer.toHtmlDocument("# Hello **World**\n<script>alert(1)</script>", darkTheme = true)
        assertTrue(html.contains("<h1>Hello <strong>World</strong></h1>"))
        assertFalse(html.contains("<script>"))
        assertTrue(html.contains("&lt;script&gt;"))
    }
}
