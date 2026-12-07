package app.wakelark.api

import android.util.Log
import kotlinx.coroutines.delay
import kotlin.coroutines.coroutineContext
import kotlin.random.Random

/**
 * RetryPolicy — defines exponential backoff for network calls.
 *
 * Formula: delay = min(baseDelay * 2^attempt + jitter, maxDelay)
 * where jitter = baseDelay * jitterFactor * random(0..1)
 *
 * Retryable: 502, 503, 504, network failure, timeout
 * Non-retryable: 400, 401, 404
 */
data class RetryPolicy(
    val maxRetries: Int = 3,
    val baseDelayMs: Long = 2000L,
    val maxDelayMs: Long = 15_000L,
    val jitterFactor: Double = 0.3
) {
    companion object {
        private const val TAG = "RetryPolicy"
    }

    /**
     * Returns the delay in milliseconds for the given attempt number (0-indexed).
     * Attempt 0 → ~2000ms, Attempt 1 → ~4000ms, Attempt 2 → ~8000ms
     */
    fun delayForAttempt(attempt: Int): Long {
        val exponential = baseDelayMs * (1L shl attempt) // baseDelay * 2^attempt
        val jitter = (baseDelayMs * jitterFactor * Random.nextDouble()).toLong()
        return (exponential + jitter).coerceAtMost(maxDelayMs)
    }

    /**
     * Returns true if the HTTP status code warrants a retry.
     */
    fun isRetryable(httpCode: Int): Boolean = httpCode in listOf(502, 503, 504)

    /**
     * Returns true if the exception is a retryable network failure.
     * Does NOT retry: IllegalStateException, NumberFormatException,
     * ClassCastException, NullPointerException, CancellationException (cancellations).
     */
    fun isRetryable(exception: Throwable): Boolean = exception is java.io.IOException
        || exception.message?.contains("connection", ignoreCase = true) == true
        || exception.message?.contains("timeout", ignoreCase = true) == true

    /**
     * Execute a suspending action with retry logic.
     * Throws after exhausting all retries, or at once when [canRetry] says the request must not be repeated.
     */
    suspend fun <T> executeWithRetry(canRetry: () -> Boolean = { true }, actionBlock: suspend () -> T): T {
        var lastException: Throwable? = null
        var attempt = 0
        while (attempt < maxRetries) {
            try {
                // invoke the suspend lambda directly — Kotlin allows `name()` call syntax
                return actionBlock()
            } catch (e: Throwable) {
                // Cancellation must propagate IMMEDIATELY — do not pass Go, do not collect retry delays.
                // This is the critical fix: checking isActive first means cancel() returns in <10ms
                // instead of burning through (2+4+8)=14s of retry delays.
                if (coroutineContext[kotlinx.coroutines.Job]?.isActive == false) {
                    throw e
                }
                lastException = e
                // [canRetry] false: the request already produced output (a reply began), so sending it again
                // would be spoken twice. The error goes up and the service says it.
                if (attempt < maxRetries - 1 && isRetryable(e) && canRetry()) {
                    val delayMs = delayForAttempt(attempt)
                    Log.w(TAG, "Retryable error — attempt ${attempt + 1}/$maxRetries after ${delayMs}ms: ${e.message}")
                    delay(delayMs)
                } else {
                    throw e
                }
            }
            attempt++
        }
        throw lastException ?: IllegalStateException("Retry logic error")
    }
}
