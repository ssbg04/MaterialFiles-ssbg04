/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.navigation

import androidx.lifecycle.MediatorLiveData
import me.zhanghai.android.files.app.GitHubUpdater
import me.zhanghai.android.files.localshare.LocalShareManager
import me.zhanghai.android.files.recyclebin.RecycleBinManager
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.storage.StorageVolumeListLiveData

object NavigationItemListLiveData : MediatorLiveData<List<NavigationItem?>>() {
    init {
        // Initialize value before we have any active observer.
        loadValue()
        addSource(Settings.STORAGES) { loadValue() }
        addSource(StorageVolumeListLiveData) { loadValue() }
        addSource(StandardDirectoriesLiveData) { loadValue() }
        addSource(Settings.BOOKMARK_DIRECTORIES) { loadValue() }
        addSource(Settings.OPEN_TABS) { loadValue() }
        addSource(TabManager.activeTabIdLiveData) { loadValue() }
        addSource(GitHubUpdater.availableUpdateLiveData) { loadValue() }
        addSource(RecycleBinManager.itemCountLiveData) { loadValue() }
        addSource(LocalShareManager.linksLiveData) { loadValue() }
    }

    private fun loadValue() {
        value = navigationItems
    }
}
