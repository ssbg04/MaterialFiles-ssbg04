/*
 * Copyright (c) 2026 Material Files Fork
 */

package me.zhanghai.android.files.provider.cloud.client

import org.junit.Assert.assertEquals
import org.junit.Test

class CloudQuotaTest {
    @Test
    fun progressPercent_computesAndClampsCorrectly() {
        assertEquals(50, CloudQuota(usedBytes = 500L, totalBytes = 1000L).progressPercent)
        assertEquals(100, CloudQuota(usedBytes = 1500L, totalBytes = 1000L).progressPercent)
        assertEquals(-1, CloudQuota(usedBytes = 500L, totalBytes = 0L).progressPercent)
    }
}
