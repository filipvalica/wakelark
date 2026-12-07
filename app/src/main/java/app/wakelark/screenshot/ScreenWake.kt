package app.wakelark.screenshot

import android.app.KeyguardManager
import android.content.Context
import android.os.Handler
import android.os.PowerManager
import app.wakelark.util.AppLogger

/**
 * A screenshot taken with the screen off came out black. The screen is woken first, the capture waits
 * for the first frame, and a locked phone is said plainly instead of sending a picture of the lock screen.
 *
 * [ScreenWakePlan] is the pure decision; [ScreenWake] is the Android side (a short wake lock that turns the screen on).
 */
object ScreenWakePlan {
    /** Time given to the display to draw its first frame after it is woken. */
    const val FIRST_FRAME_WAIT_MS = 900L
    /** The wake lock is held this long at most, so a failed capture never keeps the screen on. */
    const val HOLD_MS = 6_000L

    const val LOCKED_LINE = "The phone is locked, so I can't see the screen. Unlock it and ask again."

    const val BLACK_LINE = "The screen stayed dark, so I couldn't take the screenshot. Wake the phone and ask again."

    /** True when every sampled pixel is (nearly) black: the display had not drawn yet, and the picture is worthless. Empty is not black. */
    fun allBlack(pixels: IntArray): Boolean = pixels.isNotEmpty() && pixels.all {
        ((it shr 16) and 0xFF) < 8 && ((it shr 8) and 0xFF) < 8 && (it and 0xFF) < 8
    }

    sealed class Plan {
        /** Screen is on and unlocked. */
        object CaptureNow : Plan()
        /** Screen is off but nothing is locked: wake it, wait for the first frame, capture. */
        data class WakeThenCapture(val waitMs: Long) : Plan()
        /** Locked: say so. [wake] also turns the screen on, so the user sees the lock screen and can unlock. */
        data class Locked(val wake: Boolean, val line: String) : Plan()
    }

    fun decide(interactive: Boolean, keyguardLocked: Boolean): Plan = when {
        keyguardLocked -> Plan.Locked(wake = !interactive, line = LOCKED_LINE)
        interactive -> Plan.CaptureNow
        else -> Plan.WakeThenCapture(FIRST_FRAME_WAIT_MS)
    }
}

object ScreenWake {
    private const val TAG = "ScreenWake"

    /** Reads the screen and keyguard state and returns the plan. */
    fun plan(context: Context): ScreenWakePlan.Plan {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        return ScreenWakePlan.decide(pm?.isInteractive != false, km?.isKeyguardLocked == true)
    }

    /** A 16 x 16 grid of the picture, checked by [ScreenWakePlan.allBlack]. */
    fun isBlack(bmp: android.graphics.Bitmap): Boolean {
        val n = 16
        val px = IntArray(n * n) { bmp.getPixel((it % n) * (bmp.width - 1) / (n - 1), (it / n) * (bmp.height - 1) / (n - 1)) }
        return ScreenWakePlan.allBlack(px)
    }

    /** Turns the screen on with a lock that releases itself after [ScreenWakePlan.HOLD_MS]. */
    @Suppress("DEPRECATION")
    fun wake(context: Context, handler: Handler) {
        try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            val lock = pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE, "wakelark:screenshot")
            lock.setReferenceCounted(false)
            lock.acquire(ScreenWakePlan.HOLD_MS)
            AppLogger.i(TAG, "screen woken for the capture")
            handler.postDelayed({ try { if (lock.isHeld) lock.release() } catch (_: Exception) { } }, ScreenWakePlan.HOLD_MS)
        } catch (e: Exception) {
            AppLogger.w(TAG, "could not wake the screen: ${e.javaClass.simpleName}")
        }
    }
}
