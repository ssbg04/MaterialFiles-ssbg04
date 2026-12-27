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
 * one-tap cross-window Copy / Move.
 */
object DualWindowCoordinator {
    data class PaneEndpoint(
        val id: String,
        val pathProvider: () -> Path?,
        val reloadAction: () -> Unit
    )

    private val endpoints = ConcurrentHashMap<String, PaneEndpoint>()
    private val registrationOrder = ArrayList<String>()

    private val _windowCountLiveData = MutableLiveData(0)
    val windowCountLiveData: LiveData<Int> = _windowCountLiveData

    private val _syncTickLiveData = MutableLiveData(0L)
    val syncTickLiveData: LiveData<Long> = _syncTickLiveData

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

    private fun publish() {
        _windowCountLiveData.postValue(endpoints.size)
        _syncTickLiveData.postValue(System.currentTimeMillis())
    }
}
