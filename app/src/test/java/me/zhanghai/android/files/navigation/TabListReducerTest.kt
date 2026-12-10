/*
 * Copyright (c) 2026 Material Files Fork
 */

package me.zhanghai.android.files.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TabListReducerTest {
    private data class FakeTab(val id: Long, val path: String)

    @Test
    fun ensureInitial_createsFirstTabWhenEmpty() {
        val state = TabListReducer.ensureInitial(
            tabs = emptyList<FakeTab>(),
            activeTabId = null,
            idOf = { it.id },
            createInitial = { FakeTab(1L, "/storage/emulated/0") }
        )
        assertEquals(1, state.tabs.size)
        assertEquals(1L, state.activeTabId)
    }

    @Test
    fun openNew_appendsAndActivatesNewTab() {
        val initial = listOf(FakeTab(1L, "/a"))
        val state = TabListReducer.openNew(initial, FakeTab(2L, "/b")) { it.id }
        assertEquals(listOf(FakeTab(1L, "/a"), FakeTab(2L, "/b")), state.tabs)
        assertEquals(2L, state.activeTabId)
    }

    @Test
    fun updateActive_updatesOnlyActiveTabPath() {
        val initial = listOf(FakeTab(1L, "/a"), FakeTab(2L, "/b"))
        val state = TabListReducer.updateActive(
            tabs = initial,
            activeTabId = 2L,
            idOf = { it.id },
            transform = { it.copy(path = "/b/sub") }
        )
        assertEquals("/a", state.tabs[0].path)
        assertEquals("/b/sub", state.tabs[1].path)
    }

    @Test
    fun close_activeTabSwitchesToPreviousTab() {
        val initial = listOf(FakeTab(1L, "/a"), FakeTab(2L, "/b"), FakeTab(3L, "/c"))
        val state = TabListReducer.close(initial, activeTabId = 2L, closingId = 2L) { it.id }
        assertEquals(listOf(FakeTab(1L, "/a"), FakeTab(3L, "/c")), state.tabs)
        assertEquals(1L, state.activeTabId)
    }

    @Test
    fun close_lastRemainingTabSetsActiveNull() {
        val initial = listOf(FakeTab(1L, "/a"))
        val state = TabListReducer.close(initial, activeTabId = 1L, closingId = 1L) { it.id }
        assertEquals(0, state.tabs.size)
        assertNull(state.activeTabId)
    }
}
