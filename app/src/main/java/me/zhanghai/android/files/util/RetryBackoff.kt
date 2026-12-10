/*
 * Copyright (c) 2026 Material Files Fork
 */

package me.zhanghai.android.files.util

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlin.math.min
import kotlin.math.pow
import kotlin.random.Random

/**
 * Bounded exponential backoff with jitter for transient network calls (aligned with API_AND_SYNC.md).
 */
object RetryBackoff {
    fun computeDelayMs(
        attempt: Int,
        baseDelayMs: Long = 300L,
        maxDelayMs: Long = 5_000L,
        jitterFactor: Double = 0.25,
        randomUnit: () -> Double = { Random.nextDouble() }
    ): Long {
        require(attempt >= 0) { "attempt must be non-negative" }
        val exp = baseDelayMs * 2.0.pow(attempt.toDouble())
        val capped = min(exp, maxDelayMs.toDouble())
        val jitterRange = capped * jitterFactor.coerceIn(0.0, 1.0)
        val jitterOffset = (randomUnit().coerceIn(0.0, 1.0) * 2.0 - 1.0) * jitterRange
        return (capped + jitterOffset).toLong().coerceAtLeast(0L)
    }

    fun isRetryableHttpStatus(code: Int): Boolean = code == 429 || code in 500..599

    suspend fun <T> execute(
        maxAttempts: Int = 3,
        baseDelayMs: Long = 300L,
        maxDelayMs: Long = 5_000L,
        shouldRetry: (Throwable) -> Boolean = { true },
        block: suspend (attempt: Int) -> T
    ): T {
        var lastError: Throwable? = null
        for (attempt in 0 until maxAttempts) {
            try {
                return block(attempt)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                lastError = e
                if (attempt >= maxAttempts - 1 || !shouldRetry(e)) {
                    throw e
                }
                delay(computeDelayMs(attempt, baseDelayMs, maxDelayMs))
            }
        }
        throw lastError ?: IllegalStateException("RetryBackoff failed without exception")
    }
}
