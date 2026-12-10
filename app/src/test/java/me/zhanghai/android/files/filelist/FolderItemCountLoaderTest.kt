/*
 * Copyright (c) 2026 Material Files Fork
 */

package me.zhanghai.android.files.filelist

import org.junit.Assert.assertEquals
import org.junit.Test

class FolderItemCountLoaderTest {
    @Test
    fun countEntryNames_excludesHiddenWhenDisabled() {
        val entries = sequenceOf("photo.jpg", ".nomedia", "notes.txt", ".git", "Downloads")
        assertEquals(3, FolderItemCountLoader.countEntryNames(entries, showHiddenFiles = false))
    }

    @Test
    fun countEntryNames_includesHiddenWhenEnabled() {
        val entries = sequenceOf("photo.jpg", ".nomedia", "notes.txt", ".git", "Downloads")
        assertEquals(5, FolderItemCountLoader.countEntryNames(entries, showHiddenFiles = true))
    }

    @Test
    fun countEntryNames_emptyDirectoryReturnsZero() {
        assertEquals(0, FolderItemCountLoader.countEntryNames(emptySequence(), showHiddenFiles = false))
        assertEquals(0, FolderItemCountLoader.countEntryNames(emptySequence(), showHiddenFiles = true))
    }
}
