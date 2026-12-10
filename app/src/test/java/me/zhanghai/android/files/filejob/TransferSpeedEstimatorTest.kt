/*
 * Copyright (c) 2026 Material Files Fork
 */

package me.zhanghai.android.files.filejob

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TransferSpeedEstimatorTest {
    @Test
    fun update_computesSmoothedSpeedAndEta() {
        val estimator = TransferSpeedEstimator(alpha = 0.5, minSampleDeltaMs = 200L)
        val first = estimator.update(transferredBytes = 0L, totalBytes = 10_000L, nowMs = 1000L)
        assertEquals(0L, first.bytesPerSecond)
        assertEquals(-1L, first.etaSeconds)

        val second = estimator.update(transferredBytes = 2_000L, totalBytes = 10_000L, nowMs = 2000L)
        assertEquals(2_000L, second.bytesPerSecond)
        assertEquals(4L, second.etaSeconds)
    }

    @Test
    fun formatEtaShort_formatsSecondsMinutesHours() {
        assertEquals("45s", TransferSpeedEstimator.formatEtaShort(45L))
        assertEquals("2m 5s", TransferSpeedEstimator.formatEtaShort(125L))
        assertEquals("1h 1m", TransferSpeedEstimator.formatEtaShort(3665L))
        assertTrue(TransferSpeedEstimator.formatEtaShort(-1L).isEmpty())
    }
}
