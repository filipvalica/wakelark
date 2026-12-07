package app.wakelark.api

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class RetryPolicyTest {
    private val fast = RetryPolicy(maxRetries = 3, baseDelayMs = 1L, maxDelayMs = 2L, jitterFactor = 0.0)

    @Test fun anIoErrorBeforeAnyReplyIsRetried() = runBlocking {
        var calls = 0
        val r = fast.executeWithRetry { if (++calls < 3) throw IOException("reset") else "ok" }
        assertEquals("ok", r)
        assertEquals(3, calls)
    }

    @Test fun anIoErrorAfterTheReplyBeganIsNotRetried() = runBlocking {
        var calls = 0
        var replyStarted = false
        try {
            fast.executeWithRetry(canRetry = { !replyStarted }) {
                calls++
                replyStarted = true
                throw IOException("connection reset mid-stream")
            }
            fail("expected the error")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("mid-stream"))
        }
        assertEquals(1, calls)
    }

    @Test fun retryResumesToBeAllowedWhileNothingHasArrived() = runBlocking {
        var calls = 0
        val r = fast.executeWithRetry(canRetry = { true }) { if (++calls < 2) throw IOException("x") else calls }
        assertEquals(2, r)
    }

    @Test fun aNonRetryableErrorStillGoesUpAtOnce() = runBlocking {
        var calls = 0
        try {
            fast.executeWithRetry { calls++; throw IllegalStateException("bad") }
            fail()
        } catch (_: IllegalStateException) { }
        assertEquals(1, calls)
    }
}
