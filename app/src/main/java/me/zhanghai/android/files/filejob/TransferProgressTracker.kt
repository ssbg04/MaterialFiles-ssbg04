/*
 * Copyright (c) 2026 Material Files Fork
 */

package me.zhanghai.android.files.filejob

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToLong

/**
 * Lightweight, allocation-free EMA speed and ETA estimator for file copy/move jobs.
 */
class TransferSpeedEstimator(
    private val alpha: Double = 0.25,
    private val minSampleDeltaMs: Long = 200L
) {
    private var lastSampleTimeMs: Long = -1L
    private var lastSampleBytes: Long = 0L
    private var emaBytesPerSecond: Double = 0.0

    data class Metrics(
        val bytesPerSecond: Long,
        val etaSeconds: Long
    )

    fun update(transferredBytes: Long, totalBytes: Long, nowMs: Long): Metrics {
        if (lastSampleTimeMs < 0L) {
            lastSampleTimeMs = nowMs
            lastSampleBytes = transferredBytes
            return Metrics(0L, -1L)
        }
        val deltaMs = nowMs - lastSampleTimeMs
        if (deltaMs >= minSampleDeltaMs) {
            val deltaBytes = (transferredBytes - lastSampleBytes).coerceAtLeast(0L)
            val instantBps = (deltaBytes * 1000.0) / deltaMs.toDouble()
            emaBytesPerSecond = if (emaBytesPerSecond <= 0.0) {
                instantBps
            } else {
                alpha * instantBps + (1.0 - alpha) * emaBytesPerSecond
            }
            lastSampleTimeMs = nowMs
            lastSampleBytes = transferredBytes
        }
        val bps = emaBytesPerSecond.roundToLong().coerceAtLeast(0L)
        val remainingBytes = (totalBytes - transferredBytes).coerceAtLeast(0L)
        val eta = if (bps > 0L && totalBytes > 0L) {
            (remainingBytes / bps).coerceAtLeast(0L)
        } else {
            -1L
        }
        return Metrics(bps, eta)
    }

    companion object {
        fun formatEtaShort(etaSeconds: Long): String {
            if (etaSeconds < 0L) return ""
            val hours = etaSeconds / 3600L
            val minutes = (etaSeconds % 3600L) / 60L
            val seconds = etaSeconds % 60L
            return when {
                hours > 0L -> "${hours}h ${minutes}m"
                minutes > 0L -> "${minutes}m ${seconds}s"
                else -> "${seconds}s"
            }
        }
    }
}

data class TransferProgressState(
    val jobId: Int,
    val title: String,
    val completedFiles: Int,
    val totalFiles: Int,
    val transferredBytes: Long,
    val totalBytes: Long,
    val bytesPerSecond: Long,
    val etaSeconds: Long,
    val indeterminate: Boolean,
    val isHidden: Boolean = false
)

object FileJobProgressBus {
    private val jobs = ConcurrentHashMap<Int, TransferProgressState>()
    private val hiddenJobIds = ConcurrentHashMap.newKeySet<Int>()

    private val _activeJobsLiveData = MutableLiveData<List<TransferProgressState>>(emptyList())
    val activeJobsLiveData: LiveData<List<TransferProgressState>> = _activeJobsLiveData

    fun publish(state: TransferProgressState) {
        val withHidden = state.copy(isHidden = hiddenJobIds.contains(state.jobId))
        jobs[state.jobId] = withHidden
        emit()
    }

    fun hide(jobId: Int) {
        hiddenJobIds.add(jobId)
        jobs[jobId]?.let { jobs[jobId] = it.copy(isHidden = true) }
        emit()
    }

    fun unhideAll() {
        hiddenJobIds.clear()
        for ((id, state) in jobs) {
            jobs[id] = state.copy(isHidden = false)
        }
        emit()
    }

    fun remove(jobId: Int) {
        hiddenJobIds.remove(jobId)
        if (jobs.remove(jobId) != null) {
            emit()
        }
    }

    private fun emit() {
        _activeJobsLiveData.postValue(jobs.values.sortedBy { it.jobId })
    }
}
