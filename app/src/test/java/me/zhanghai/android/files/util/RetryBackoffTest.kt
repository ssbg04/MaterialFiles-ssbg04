/*
 * Copyright (c) 2026 Material Files Fork
 */

package me.zhanghai.android.files.util

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class RetryBackoffTest {
    @Test
    fun computeDelayMs_growsExponentiallyAndCaps() {
        val d0 = RetryBackoff.computeDelayMs(0, baseDelayMs = 200L, maxDelayMs = 1000L, jitterFactor = 0.0)
        val d1 = RetryBackoff.computeDelayMs(1, baseDelayMs = 200L, maxDelayMs = 1000L, jitterFactor = 0.0)
        val d2 = RetryBackoff.computeDelayMs(2, baseDelayMs = 200L, maxDelayMs = 1000L, jitterFactor = 0.0)
        val d3 = RetryBackoff.computeDelayMs(3, baseDelayMs = 200L, maxDelayMs = 1000L, jitterFactor = 0.0)
        assertEquals(200L, d0)
        assertEquals(400L, d1)
        assertEquals(800L, d2)
        assertEquals(1000L, d3)
    }

    @Test
    fun isRetryableHttpStatus_matchesTransientCodesOnly() {
        assertTrue(RetryBackoff.isRetryableHttpStatus(429))
        assertTrue(RetryBackoff.isRetryableHttpStatus(500))
        assertTrue(RetryBackoff.isRetryableHttpStatus(503))
        assertFalse(RetryBackoff.isRetryableHttpStatus(400))
        assertFalse(RetryBackoff.isRetryableHttpStatus(404))
    }

    @Test
    fun execute_retriesTransientFailureThenSucceeds() = runTest {
        var attempts = 0
        val result = RetryBackoff.execute(maxAttempts = 3, baseDelayMs = 1L, maxDelayMs = 5L) {
            attempts++
            if (attempts < 3) {
                throw IOException("temporary")
            }
            "ok"
        }
        assertEquals("ok", result)
        assertEquals(3, attempts)
    }
}
