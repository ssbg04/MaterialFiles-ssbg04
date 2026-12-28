/*
 * Copyright (c) 2026 Filetalino
 */

package me.zhanghai.android.files.filelist

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import java8.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

/**
 * Coordinates active file browser windows/panes (both in-app split panes and OS multi-window
 * instances). When 2 windows are open, they connect and expose each other's live target path for
 * one-tap cross-window Copy / Move and drag-and-drop.
 */
object DualWindowCoordinator {
    data class PaneEndpoint(
        val id: String,
        val pathProvider: () -> Path?,
        val reloadAction: () -> Unit
    )

    data class DragPayload(
        val sourceIsSecondary: Boolean,
        val path: Path,
        val displayName: String
    )

    private val endpoints = ConcurrentHashMap<String, PaneEndpoint>()
    private val registrationOrder = ArrayList<String>()

    private val _windowCountLiveData = MutableLiveData(0)
    val windowCountLiveData: LiveData<Int> = _windowCountLiveData

    private val _syncTickLiveData = MutableLiveData(0L)
    val syncTickLiveData: LiveData<Long> = _syncTickLiveData

    private val _splitOpenLiveData = MutableLiveData(false)
    val splitOpenLiveData: LiveData<Boolean> = _splitOpenLiveData

    private val _activePaneIsSecondaryLiveData = MutableLiveData(false)
    val activePaneIsSecondaryLiveData: LiveData<Boolean> = _activePaneIsSecondaryLiveData

    @Volatile
    var pendingDrag: DragPayload? = null

    val isSplitOpen: Boolean
        get() = _splitOpenLiveData.value == true

    val activePaneIsSecondary: Boolean
        get() = _activePaneIsSecondaryLiveData.value == true

    fun setSplitOpen(open: Boolean) {
        if (_splitOpenLiveData.value != open) {
            _splitOpenLiveData.postValue(open)
        }
        if (!open) {
            setActivePane(isSecondary = false)
        }
    }

    fun setActivePane(isSecondary: Boolean) {
        if (_activePaneIsSecondaryLiveData.value != isSecondary) {
            _activePaneIsSecondaryLiveData.postValue(isSecondary)
        }
    }

    @Synchronized
    fun register(id: String, pathProvider: () -> Path?, reloadAction: () -> Unit) {
        endpoints[id] = PaneEndpoint(id, pathProvider, reloadAction)
        if (id !in registrationOrder) {
            registrationOrder.add(id)
        }
        publish()
    }

    @Synchronized
    fun unregister(id: String) {
        endpoints.remove(id)
        registrationOrder.remove(id)
        publish()
    }

    @Synchronized
    fun notifyPathChanged() {
        _syncTickLiveData.postValue(System.currentTimeMillis())
    }

    @Synchronized
    fun isDualConnected(): Boolean = endpoints.size >= 2

    @Synchronized
    fun getOtherWindowPath(selfId: String): Path? {
        if (endpoints.size < 2) return null
        val otherId = registrationOrder.firstOrNull { it != selfId && endpoints.containsKey(it) }
            ?: return null
        return try {
            endpoints[otherId]?.pathProvider?.invoke()
        } catch (_: Exception) {
            null
        }
    }

    @Synchronized
    fun reloadOtherWindow(selfId: String) {
        for ((id, ep) in endpoints) {
            if (id != selfId) {
                try {
                    ep.reloadAction()
                } catch (_: Exception) {
                }
            }
        }
    }

    @Synchronized
    fun reloadAll() {
        for ((_, ep) in endpoints) {
            try {
                ep.reloadAction()
            } catch (_: Exception) {
            }
        }
    }

    private fun publish() {
        _windowCountLiveData.postValue(endpoints.size)
        _syncTickLiveData.postValue(System.currentTimeMillis())
    }
}
