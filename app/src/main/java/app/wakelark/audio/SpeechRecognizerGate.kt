package app.wakelark.audio

import android.os.SystemClock
import app.wakelark.util.AppLogger

/**
 * Serializes SpeechRecognizer ownership across wake-word and STT paths.
 *
 * Samsung's recognition service is particularly sensitive to rapid teardown/restart across
 * multiple callers in one process. A short global cooldown after release materially reduces
 * ERROR_CLIENT / service-disconnected churn.
 */
object SpeechRecognizerGate {
    private const val TAG = "SpeechRecognizerGate"

    private val lock = Any()
    private var activeOwner: String? = null
    private var lastReleasedBy: String? = null
    private var lastReleasedAtMs: Long = 0L

    fun tryAcquire(owner: String, cooldownMs: Long): Boolean {
        synchronized(lock) {
            val currentOwner = activeOwner
            if (currentOwner != null && currentOwner != owner) {
                AppLogger.d(TAG, "Acquire blocked for $owner — activeOwner=$currentOwner")
                return false
            }
            val remainingCooldown = remainingCooldownLocked(cooldownMs)
            if (currentOwner == null && remainingCooldown > 0) {
                AppLogger.d(
                    TAG,
                    "Acquire blocked for $owner — cooldown ${remainingCooldown}ms after $lastReleasedBy"
                )
                return false
            }
            activeOwner = owner
            return true
        }
    }

    fun release(owner: String) {
        synchronized(lock) {
            if (activeOwner != owner) {
                return
            }
            activeOwner = null
            lastReleasedBy = owner
            lastReleasedAtMs = SystemClock.elapsedRealtime()
            AppLogger.d(TAG, "Released by $owner")
        }
    }

    fun blockedReason(owner: String, cooldownMs: Long): String {
        synchronized(lock) {
            val currentOwner = activeOwner
            if (currentOwner != null && currentOwner != owner) {
                return "activeOwner=$currentOwner"
            }
            val remainingCooldown = remainingCooldownLocked(cooldownMs)
            if (remainingCooldown > 0) {
                return "cooldown=${remainingCooldown}ms after $lastReleasedBy"
            }
            return "available"
        }
    }

    fun suggestedRetryDelayMs(cooldownMs: Long, floorMs: Long = 200L): Long {
        synchronized(lock) {
            return remainingCooldownLocked(cooldownMs).coerceAtLeast(floorMs)
        }
    }

    private fun remainingCooldownLocked(cooldownMs: Long): Long {
        return ((lastReleasedAtMs + cooldownMs) - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
    }
}
