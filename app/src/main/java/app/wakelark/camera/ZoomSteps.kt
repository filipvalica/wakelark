package app.wakelark.camera

import kotlin.math.abs
import kotlin.math.floor

/**
 * The few manual zoom words ("zoom in", "zoom out"): small steps on the camera's own ratio,
 * clamped to its range. "Zoom out" resets to 1x, so there is no number to
 * say. Pure Kotlin.
 */
object ZoomSteps {
    const val STEP = 1.0f
    const val STEP_MORE = 2.0f

    fun next(cmd: CameraModeCommand, current: Float, minZoom: Float, maxZoom: Float): Float? {
        val raw = when (cmd) {
            CameraModeCommand.ZOOM_IN -> current + STEP
            CameraModeCommand.ZOOM_IN_MORE -> current + STEP_MORE
            CameraModeCommand.ZOOM_MAX -> maxZoom
            CameraModeCommand.ZOOM_RESET -> 1f
            else -> return null
        }
        return (floor(raw.coerceIn(minZoom, maxZoom) * 10f) / 10f).coerceIn(minZoom, maxZoom)
    }

    /** A zoom that never answers (the camera screen closed under it) ends the turn after this long. */
    const val WATCHDOG_MS = 3_000L
    const val CANT_ZOOM = "I can't zoom right now."

    /** The line for a finished or failed ([change] null) zoom. */
    fun reply(cmd: CameraModeCommand, change: CameraMode.ZoomChange?): String =
        if (change == null) CANT_ZOOM else say(cmd, change.before, change.after, change.max)

    /** The one short report after the action. */
    fun say(cmd: CameraModeCommand, before: Float, after: Float, maxZoom: Float): String = when {
        cmd == CameraModeCommand.ZOOM_RESET -> "Zoom reset."
        after >= maxZoom - 0.05f && before >= maxZoom - 0.05f -> "That is as far as it zooms."
        else -> "Zoomed to ${times(after)}."
    }

    fun times(r: Float): String {
        val whole = abs(r - Math.round(r)) < 0.05f
        return if (whole) "${Math.round(r)} times" else "${"%.1f".format(java.util.Locale.US, r)} times"
    }
}
