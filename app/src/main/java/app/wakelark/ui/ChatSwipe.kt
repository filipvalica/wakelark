package app.wakelark.ui

import android.app.Activity
import android.view.MotionEvent
import app.wakelark.util.AppLogger
import kotlin.math.abs

/**
 * A horizontal swipe: right opens the side drawer ([NavDrawer]), left closes it (v66; v65 paged between screens, 2026-11-17).
 * [decide] is a pure decision so the thresholds are tested.
 */
object ChatSwipe {
    enum class Go { RIGHT, LEFT }

    /** A drag of any speed past this share of the screen width counts as a swipe. */
    const val DRAG_FRACTION = 0.4f
    const val MIN_DISTANCE_DP = 56f
    const val MIN_SPEED_DP_PER_S = 180f
    /** Longer than this is a drag or a long press, not a swipe. */
    const val MAX_MS = 900L
    /** Horizontal travel must be at least this many times the vertical travel. */
    const val HORIZONTAL_RATIO = 1.5f
    /** Horizontal travel past this that is still not a swipe is logged as a near miss. */
    const val NEAR_MISS_DP = 32f

    /**
     * v66: no edge rule, and a slow drag counts once it crosses [DRAG_FRACTION] of the screen, as on a home screen. The
     * 2026-11-17 21:24 test log: every miss started within 24 dp of an edge (x=17 dp going right, x=354 of 360 dp going
     * left, 300+ dp across) or was a slow drag (1.1 to 1.4 s). When Android takes an edge swipe as Back, it cancels the
     * touch, and [SwipeWatcher] drops a cancelled touch, so the two never both fire.
     */
    fun decide(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long, widthPx: Float, density: Float): Go? {
        if (durationMs <= 0L) return null
        val dx = endX - startX
        val dy = endY - startY
        if (abs(dx) < MIN_DISTANCE_DP * density) return null
        if (abs(dx) < HORIZONTAL_RATIO * abs(dy)) return null
        val fling = durationMs <= MAX_MS && abs(dx) / density / (durationMs / 1000f) >= MIN_SPEED_DP_PER_S
        if (!fling && abs(dx) < DRAG_FRACTION * widthPx) return null
        return if (dx > 0) Go.RIGHT else Go.LEFT
    }
}

/**
 * Watches an activity's touches for a swipe: only watched, never consumed, so scrolling, selection, long-press and
 * typing behave as before. [ignore] marks touches that start where a horizontal drag means something else (the input field).
 */
class SwipeWatcher(private val activity: Activity, private val ignore: (MotionEvent) -> Boolean = { false }, private val onSwipe: (ChatSwipe.Go) -> Unit) {
    private var downX = 0f
    private var downY = 0f
    private var downAt = 0L
    private var tracking = false

    fun watch(ev: MotionEvent) {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { tracking = !ignore(ev); downX = ev.rawX; downY = ev.rawY; downAt = ev.eventTime }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> tracking = false
            MotionEvent.ACTION_UP -> if (tracking) {
                tracking = false
                val m = activity.resources.displayMetrics
                val go = ChatSwipe.decide(downX, downY, ev.rawX, ev.rawY, ev.eventTime - downAt, m.widthPixels.toFloat(), m.density)
                if (go == null) {
                    if (abs(ev.rawX - downX) / m.density >= ChatSwipe.NEAR_MISS_DP) AppLogger.i(TAG, "Swipe missed on ${activity.javaClass.simpleName}: " +
                        "dx=${((ev.rawX - downX) / m.density).toInt()}dp dy=${((ev.rawY - downY) / m.density).toInt()}dp in ${ev.eventTime - downAt} ms, " +
                        "from x=${(downX / m.density).toInt()}dp")
                    return
                }
                AppLogger.i(TAG, "Swipe $go on ${activity.javaClass.simpleName}")
                onSwipe(go)
            }
        }
    }

    private companion object { const val TAG = "Swipe" }
}
