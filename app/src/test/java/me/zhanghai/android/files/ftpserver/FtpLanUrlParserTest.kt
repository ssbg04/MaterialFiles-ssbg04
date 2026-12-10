/*
 * Copyright (c) 2026 Material Files Fork
 */

package me.zhanghai.android.files.ftpserver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FtpLanUrlParserTest {
    @Test
    fun parseLanAddress_handlesHostPortAndUrl() {
        assertEquals("192.168.1.5" to 2121, FtpLanUrlParser.parseLanAddress("192.168.1.5"))
        assertEquals("192.168.1.5" to 8021, FtpLanUrlParser.parseLanAddress("192.168.1.5:8021"))
        assertEquals("192.168.1.9" to 2121, FtpLanUrlParser.parseLanAddress("ftp://user@192.168.1.9:2121/"))
        assertNull(FtpLanUrlParser.parseLanAddress("   "))
        assertNull(FtpLanUrlParser.parseLanAddress("192.168.1.5:99999"))
    }
}
