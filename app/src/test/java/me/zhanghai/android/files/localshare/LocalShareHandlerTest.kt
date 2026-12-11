/*
 * Copyright (c) 2026 Material Files Fork
 */

package me.zhanghai.android.files.localshare

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LocalShareHandlerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun pathTraversal_isBlocked() {
        val root = tempFolder.newFolder("shared")
        File(tempFolder.root, "secret.txt").writeText("top secret")
        assertNull(LocalShareSecurity.resolveSafeChild(root, "../secret.txt"))
        assertNotNull(LocalShareSecurity.resolveSafeChild(root, "ok.txt"))
    }

    @Test
    fun restrictedLink_requiresPinAndSetsCookie() {
        val storeDir = tempFolder.newFolder("store")
        val sharedDir = tempFolder.newFolder("dir")
        File(sharedDir, "hello.txt").writeText("world")
        val store = LocalShareStore(storeDir)
        val link = LocalShareLink(
            token = "tok1234567890",
            hostKey = "hostkey1234567890",
            targetPath = sharedDir.absolutePath,
            displayName = "dir",
            isDirectory = true,
            role = LocalShareRole.COMMENTER,
            access = LocalShareAccess.RESTRICTED,
            pin = "654321",
            expiresAtMillis = 0L,
            createdAtMillis = 1000L,
            publicRelayEnabled = false
        )
        store.upsert(link)
        val handler = LocalShareRequestHandler(store)

        val unauth = handler.handle(SimpleHttpRequest("GET", "/s/tok1234567890", "", emptyMap(), ByteArray(0)))
        assertEquals(401, unauth.status)

        val unlock = handler.handle(
            SimpleHttpRequest("POST", "/s/tok1234567890/unlock", "", emptyMap(), "pin=654321".toByteArray())
        )
        assertEquals(303, unlock.status)
        val cookie = unlock.headers["Set-Cookie"]!!.substringBefore(';')

        val ok = handler.handle(
            SimpleHttpRequest("GET", "/s/tok1234567890", "", mapOf("cookie" to cookie), ByteArray(0))
        )
        assertEquals(200, ok.status)

        val commentResp = handler.handle(
            SimpleHttpRequest(
                "POST", "/s/tok1234567890/comment", "",
                mapOf("cookie" to cookie),
                "author=Alex&text=Nice+file".toByteArray()
            )
        )
        assertEquals(303, commentResp.status)
        assertEquals(1, store.listComments("tok1234567890").size)

        // Commenter cannot delete (Editor required).
        val delResp = handler.handle(
            SimpleHttpRequest(
                "POST", "/s/tok1234567890/delete", "",
                mapOf("cookie" to cookie),
                "p=hello.txt".toByteArray()
            )
        )
        assertEquals(403, delResp.status)
        assertTrue(File(sharedDir, "hello.txt").exists())
    }

    @Test
    fun expiredLink_returns410() {
        val storeDir = tempFolder.newFolder("store2")
        val sharedFile = tempFolder.newFile("note.txt").apply { writeText("hi") }
        val store = LocalShareStore(storeDir)
        store.upsert(
            LocalShareLink(
                token = "exp1234567890",
                hostKey = "hostkey1234567890",
                targetPath = sharedFile.absolutePath,
                displayName = "note.txt",
                isDirectory = false,
                role = LocalShareRole.VIEWER,
                access = LocalShareAccess.ANYONE_WITH_LINK,
                pin = "111111",
                expiresAtMillis = 5000L,
                createdAtMillis = 1000L,
                publicRelayEnabled = false
            )
        )
        val handler = LocalShareRequestHandler(store)
        val resp = handler.handle(
            SimpleHttpRequest("GET", "/s/exp1234567890", "", emptyMap(), ByteArray(0)),
            nowMillis = 6000L
        )
        assertEquals(410, resp.status)
        assertFalse(LocalShareSecurity.canPerform(LocalShareRole.VIEWER, ShareAction.COMMENT))
    }

    @Test
    fun mediaPreviewThumbnailAndVideoRangePlayback() {
        val storeDir = tempFolder.newFolder("store3")
        val mediaDir = tempFolder.newFolder("media")
        File(mediaDir, "photo.jpg").writeBytes(ByteArray(128) { 1 })
        File(mediaDir, "clip.mp4").writeBytes(ByteArray(1000) { (it % 251).toByte() })
        val store = LocalShareStore(storeDir)
        store.upsert(
            LocalShareLink(
                token = "med1234567890",
                hostKey = "hostkey1234567890",
                targetPath = mediaDir.absolutePath,
                displayName = "media",
                isDirectory = true,
                role = LocalShareRole.VIEWER,
                access = LocalShareAccess.ANYONE_WITH_LINK,
                pin = "123456",
                expiresAtMillis = 0L,
                createdAtMillis = 1000L,
                publicRelayEnabled = true
            )
        )
        val fakeThumb = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())
        val handler = LocalShareRequestHandler(store) { _, _ -> fakeThumb }

        val page = handler.handle(SimpleHttpRequest("GET", "/s/med1234567890", "", emptyMap(), ByteArray(0)))
        val html = page.body.toString(Charsets.UTF_8)
        assertEquals(200, page.status)
        assertTrue(html.contains("/s/med1234567890/thumb?p=photo.jpg"))
        assertTrue(html.contains("/s/med1234567890/thumb?p=clip.mp4"))
        assertTrue(html.contains("openMedia('video'"))

        val thumb = handler.handle(SimpleHttpRequest("GET", "/s/med1234567890/thumb", "p=clip.mp4", emptyMap(), ByteArray(0)))
        assertEquals(200, thumb.status)
        assertEquals("image/jpeg", thumb.headers["Content-Type"])
        assertEquals(fakeThumb.size, thumb.body.size)

        val rangeResp = handler.handle(
            SimpleHttpRequest("GET", "/s/med1234567890/view", "p=clip.mp4", mapOf("range" to "bytes=0-"), ByteArray(0)),
            maxRangeChunkBytes = 256L
        )
        assertEquals(206, rangeResp.status)
        assertEquals("bytes 0-255/1000", rangeResp.headers["Content-Range"])
        assertEquals("256", rangeResp.headers["Content-Length"])
        assertEquals(0L..255L, rangeResp.bodyRange)
    }
}
