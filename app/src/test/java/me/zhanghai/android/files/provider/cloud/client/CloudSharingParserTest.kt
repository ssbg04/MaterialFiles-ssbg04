/*
 * Copyright (c) 2026 Material Files Fork
 */

package me.zhanghai.android.files.provider.cloud.client

import org.junit.Assert.assertEquals
import org.junit.Test

class CloudSharingParserTest {
    @Test
    fun buildGDriveFallbackLink_distinguishesFileAndFolder() {
        assertEquals(
            "https://drive.google.com/file/d/abc123/view",
            CloudSharingParser.buildGDriveFallbackLink("abc123", isDirectory = false)
        )
        assertEquals(
            "https://drive.google.com/drive/folders/dir456",
            CloudSharingParser.buildGDriveFallbackLink("dir456", isDirectory = true)
        )
    }

    @Test
    fun resolveAccessLevelFromRoles_mapsCorrectly() {
        assertEquals(
            CloudAccessLevel.RESTRICTED,
            CloudSharingParser.resolveAccessLevelFromRoles(emptyList())
        )
        assertEquals(
            CloudAccessLevel.ANYONE_VIEW,
            CloudSharingParser.resolveAccessLevelFromRoles(listOf("reader"))
        )
        assertEquals(
            CloudAccessLevel.ANYONE_EDIT,
            CloudSharingParser.resolveAccessLevelFromRoles(listOf("reader", "writer"))
        )
    }
}
