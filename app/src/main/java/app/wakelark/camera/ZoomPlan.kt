package app.wakelark.camera

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Automatic zoom toward a target (owner request 2026-10-30: "take a picture of that license
 * plate", "what does that sign say"). The first look is a wide frame; the model returns the
 * target's box with request "zoom_to". Camera zoom is anchored on the centre of the view, so
 * the ratio is bounded by how far the box (plus margin) sits from the centre as well as by its
 * size; the full-resolution still taken at that ratio is then cut down to the box. Pure Kotlin.
 */
object ZoomPlan {
    /** Share of the box size kept around it on every side. */
    const val MARGIN = 0.15f
    /** Higher than this is mostly hand shake and sensor noise. */
    const val MAX_AUTO = 8f
    /** A gain under this is not worth a second picture; the first frame is cropped instead. */
    const val MIN_GAIN = 1.3f
    /** The crop sent is never narrower than this share of the view. */
    private const val MIN_CROP = 0.12f

    /** A crop as fractions (0 to 1) of the upright view, so it is independent of pixel sizes. */
    data class NormBox(val x1: Float, val y1: Float, val x2: Float, val y2: Float)

    /** [ratio] is the camera zoom to set; [crop] is where the target sits in the picture taken at it. */
    data class Plan(val ratio: Float, val crop: NormBox, val zoomed: Boolean)

    /**
     * [box] is in pixels of a [frameW] x [frameH] view taken at zoom [current]. Returns the new
     * absolute ratio (never below [current]), floored to 0.1; [current] itself when zooming
     * would gain less than [MIN_GAIN].
     */
    fun ratioFor(box: Box, frameW: Int, frameH: Int, current: Float, minZoom: Float, maxZoom: Float, margin: Float = MARGIN): Float {
        if (frameW <= 0 || frameH <= 0 || box.width <= 0f || box.height <= 0f) return current
        val padX = box.width * margin
        val padY = box.height * margin
        val cx = frameW / 2f
        val cy = frameH / 2f
        val dx = max(abs(box.x1 - padX - cx), abs(box.x2 + padX - cx))
        val dy = max(abs(box.y1 - padY - cy), abs(box.y2 + padY - cy))
        val gain = min(if (dx <= 0f) Float.MAX_VALUE else cx / dx, if (dy <= 0f) Float.MAX_VALUE else cy / dy)
        val top = min(maxZoom, MAX_AUTO)
        val target = min(current * gain, top)
        if (target / current < MIN_GAIN) return current
        val floored = floor(target * 10f) / 10f
        return max(current, min(floored, top)).coerceAtLeast(minZoom)
    }

    /** Where [box] ends up after the view is zoomed in by [gain] about its centre, padded and clamped. */
    fun cropFor(box: Box, frameW: Int, frameH: Int, gain: Float, margin: Float = MARGIN): NormBox {
        val cx = frameW / 2f
        val cy = frameH / 2f
        fun x(v: Float) = ((v - cx) * gain + cx) / frameW
        fun y(v: Float) = ((v - cy) * gain + cy) / frameH
        var x1 = x(box.x1); var x2 = x(box.x2); var y1 = y(box.y1); var y2 = y(box.y2)
        val padX = (x2 - x1) * margin
        val padY = (y2 - y1) * margin
        x1 -= padX; x2 += padX; y1 -= padY; y2 += padY
        val (cx1, cx2) = span(x1, x2)
        val (cy1, cy2) = span(y1, y2)
        return NormBox(cx1, cy1, cx2, cy2)
    }

    /** [a]..[b] widened to at least [MIN_CROP] about its middle, then slid back inside 0..1 and clamped. */
    private fun span(a: Float, b: Float): Pair<Float, Float> {
        var lo = a; var hi = b
        if (hi - lo < MIN_CROP) { val m = (lo + hi) / 2; lo = m - MIN_CROP / 2; hi = m + MIN_CROP / 2 }
        if (lo < 0f) { hi -= lo; lo = 0f }
        if (hi > 1f) { lo -= hi - 1f; hi = 1f }
        return lo.coerceIn(0f, 1f) to hi.coerceIn(0f, 1f)
    }

    fun plan(box: Box, frameW: Int, frameH: Int, current: Float, minZoom: Float, maxZoom: Float): Plan {
        val ratio = ratioFor(box, frameW, frameH, current, minZoom, maxZoom)
        val gain = ratio / current
        return Plan(ratio, cropFor(box, frameW, frameH, gain), zoomed = gain > 1.0001f)
    }

    /** A rectangle in whole pixels. */
    data class IRect(val l: Int, val t: Int, val r: Int, val b: Int)

    /**
     * The crop as a pixel rectangle in the SENSOR-orientation buffer of a still whose upright
     * size is [uprightW] x [uprightH]. [rotation] is the clockwise turn that makes the buffer
     * upright (ImageInfo.rotationDegrees). BitmapRegionDecoder works in buffer coordinates.
     */
    fun sensorRect(c: NormBox, uprightW: Int, uprightH: Int, rotation: Int): IRect {
        val ux1 = c.x1 * uprightW; val ux2 = c.x2 * uprightW
        val uy1 = c.y1 * uprightH; val uy2 = c.y2 * uprightH
        val rot = ((rotation % 360) + 360) % 360
        // Buffer size: the upright size, swapped for a quarter turn.
        val sw = if (rot % 180 == 0) uprightW else uprightH
        val sh = if (rot % 180 == 0) uprightH else uprightW
        fun pt(xu: Float, yu: Float): Pair<Float, Float> = when (rot) {
            90 -> yu to (sh - xu)
            180 -> (sw - xu) to (sh - yu)
            270 -> (sw - yu) to xu
            else -> xu to yu
        }
        val a = pt(ux1, uy1)
        val b = pt(ux2, uy2)
        val l = floor(min(a.first, b.first)).toInt().coerceIn(0, sw - 1)
        val t = floor(min(a.second, b.second)).toInt().coerceIn(0, sh - 1)
        val r = Math.ceil(max(a.first, b.first).toDouble()).toInt().coerceIn(l + 1, sw)
        val bt = Math.ceil(max(a.second, b.second).toDouble()).toInt().coerceIn(t + 1, sh)
        return IRect(l, t, r, bt)
    }

    /** Largest power-of-two decode sample that keeps the long side of a [w] x [h] region at or above [target]. */
    fun sampleFor(w: Int, h: Int, target: Int): Int {
        var s = 1
        val long = max(w, h)
        while (long / (s * 2) >= target) s *= 2
        return s
    }
}
