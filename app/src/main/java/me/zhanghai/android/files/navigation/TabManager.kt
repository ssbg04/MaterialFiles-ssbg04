/*
 * Copyright (c) 2026 Material Files Fork
 */

package me.zhanghai.android.files.navigation

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import java8.nio.file.Path
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.valueCompat

/**
 * Pure tab state transitions separated from Android persistence so JVM unit tests can verify
 * tab creation, switching, path updates, and closing behavior deterministically.
 */
object TabListReducer {
    data class State<T>(
        val tabs: List<T>,
        val activeTabId: Long?
    )

    fun <T> ensureInitial(
        tabs: List<T>,
        activeTabId: Long?,
        idOf: (T) -> Long,
        createInitial: () -> T
    ): State<T> {
        if (tabs.isEmpty()) {
            val initial = createInitial()
            return State(listOf(initial), idOf(initial))
        }
        val resolvedActiveId = if (activeTabId != null && tabs.any { idOf(it) == activeTabId }) {
            activeTabId
        } else {
            idOf(tabs.first())
        }
        return State(tabs, resolvedActiveId)
    }

    fun <T> openNew(
        tabs: List<T>,
        newTab: T,
        idOf: (T) -> Long
    ): State<T> = State(tabs + newTab, idOf(newTab))

    fun <T> updateActive(
        tabs: List<T>,
        activeTabId: Long?,
        idOf: (T) -> Long,
        transform: (T) -> T
    ): State<T> {
        if (activeTabId == null || tabs.isEmpty()) {
            return State(tabs, activeTabId)
        }
        var changed = false
        val updated = tabs.map { tab ->
            if (idOf(tab) == activeTabId) {
                val next = transform(tab)
                if (next != tab) {
                    changed = true
                }
                next
            } else {
                tab
            }
        }
        return State(if (changed) updated else tabs, activeTabId)
    }

    fun <T> close(
        tabs: List<T>,
        activeTabId: Long?,
        closingId: Long,
        idOf: (T) -> Long
    ): State<T> {
        val index = tabs.indexOfFirst { idOf(it) == closingId }
        if (index == -1) {
            return State(tabs, activeTabId)
        }
        val remaining = tabs.toMutableList().apply { removeAt(index) }
        val nextActiveId = when {
            remaining.isEmpty() -> null
            activeTabId == closingId -> {
                val fallbackIndex = (index - 1).coerceAtLeast(0).coerceAtMost(remaining.lastIndex)
                idOf(remaining[fallbackIndex])
            }
            else -> activeTabId
        }
        return State(remaining, nextActiveId)
    }
}

object TabManager {
    private val _activeTabIdLiveData = MutableLiveData<Long?>(null)
    val activeTabIdLiveData: LiveData<Long?> = _activeTabIdLiveData

    val activeTabId: Long?
        get() = _activeTabIdLiveData.value

    val tabs: List<TabItem>
        get() = Settings.OPEN_TABS.valueCompat

    fun ensureInitialTab(currentPath: Path): TabItem {
        val currentTabs = Settings.OPEN_TABS.valueCompat
        val state = TabListReducer.ensureInitial(
            tabs = currentTabs,
            activeTabId = _activeTabIdLiveData.value,
            idOf = { it.id },
            createInitial = { TabItem(currentPath) }
        )
        if (state.tabs != currentTabs) {
            Settings.OPEN_TABS.putValue(state.tabs)
        }
        if (_activeTabIdLiveData.value != state.activeTabId) {
            _activeTabIdLiveData.value = state.activeTabId
        }
        return state.tabs.first { it.id == state.activeTabId }
    }

    fun openNewTab(path: Path): TabItem {
        val currentTabs = Settings.OPEN_TABS.valueCompat
        val newTab = TabItem(path)
        val state = TabListReducer.openNew(currentTabs, newTab) { it.id }
        Settings.OPEN_TABS.putValue(state.tabs)
        _activeTabIdLiveData.value = state.activeTabId
        return newTab
    }

    fun updateActiveTabPath(path: Path) {
        val currentTabs = Settings.OPEN_TABS.valueCompat
        val currentActiveId = _activeTabIdLiveData.value
        if (currentTabs.isEmpty() || currentActiveId == null) {
            ensureInitialTab(path)
            return
        }
        val state = TabListReducer.updateActive(
            tabs = currentTabs,
            activeTabId = currentActiveId,
            idOf = { it.id },
            transform = { tab -> if (tab.path == path) tab else tab.copy(path = path) }
        )
        if (state.tabs !== currentTabs) {
            Settings.OPEN_TABS.putValue(state.tabs)
        }
    }

    fun switchToTab(tab: TabItem) {
        if (_activeTabIdLiveData.value != tab.id) {
            _activeTabIdLiveData.value = tab.id
        }
    }

    /**
     * Closes [tab]. Returns the newly active tab if switching is needed, or null if no tabs remain.
     */
    fun closeTab(tab: TabItem): TabItem? {
        val currentTabs = Settings.OPEN_TABS.valueCompat
        val state = TabListReducer.close(
            tabs = currentTabs,
            activeTabId = _activeTabIdLiveData.value,
            closingId = tab.id,
            idOf = { it.id }
        )
        Settings.OPEN_TABS.putValue(state.tabs)
        _activeTabIdLiveData.value = state.activeTabId
        return state.activeTabId?.let { id -> state.tabs.firstOrNull { it.id == id } }
    }
}
