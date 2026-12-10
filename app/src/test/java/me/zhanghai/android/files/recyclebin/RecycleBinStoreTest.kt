/*
 * Copyright (c) 2026 Material Files Fork
 */

package me.zhanghai.android.files.recyclebin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RecycleBinStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun moveToTrash_andRestore_roundTripsFile() {
        val trashRoot = tempFolder.newFolder("trash")
        val workDir = tempFolder.newFolder("work")
        val file = File(workDir, "report.txt").apply { writeText("hello recycle bin") }
        val store = RecycleBinStore(trashRoot)

        val trashed = store.moveFileToTrash(file)
        assertNotNull(trashed)
        assertFalse(file.exists())
        assertEquals(1, store.listItems().size)

        assertTrue(store.restore(trashed!!))
        assertTrue(file.exists())
        assertEquals("hello recycle bin", file.readText())
        assertEquals(0, store.listItems().size)
    }

    @Test
    fun deletePermanently_andEmptyTrash_clearItems() {
        val trashRoot = tempFolder.newFolder("trash2")
        val workDir = tempFolder.newFolder("work2")
        val f1 = File(workDir, "a.txt").apply { writeText("a") }
        val f2 = File(workDir, "b.txt").apply { writeText("b") }
        val store = RecycleBinStore(trashRoot)

        val t1 = store.moveFileToTrash(f1)!!
        store.moveFileToTrash(f2)!!
        assertEquals(2, store.listItems().size)

        assertTrue(store.deletePermanently(t1))
        assertEquals(1, store.listItems().size)

        assertEquals(1, store.emptyTrash())
        assertEquals(0, store.listItems().size)
    }
}
