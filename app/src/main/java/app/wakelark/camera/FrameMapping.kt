package app.wakelark.camera

import kotlin.math.min

/**
 * Frame pixels to view pixels, as an affine transform: x' = a x + b y + tx, y' = c x + d y + ty.
 * The overlay never works the mapping out by hand: on the frozen frame it takes the ImageView's
 * own image matrix ([fromMatrixValues]), so the boxes land exactly where the picture is drawn in
 * portrait or landscape; [fitCenter] is the same mapping in pure Kotlin for the tests. A later
 * phase that draws on the live preview can pass the camera controller's transform the same way.
 */
data class FrameMapping(val a: Float, val b: Float, val c: Float, val d: Float, val tx: Float, val ty: Float) {
    fun x(x: Float, y: Float) = a * x + b * y + tx
    fun y(x: Float, y: Float) = c * x + d * y + ty

    /** The view-space box (corners re-sorted, so a rotation or mirror still gives x1 < x2). */
    fun map(box: Box): Box {
        val xs = floatArrayOf(x(box.x1, box.y1), x(box.x2, box.y1), x(box.x1, box.y2), x(box.x2, box.y2))
        val ys = floatArrayOf(y(box.x1, box.y1), y(box.x2, box.y1), y(box.x1, box.y2), y(box.x2, box.y2))
        return Box(xs.min(), ys.min(), xs.max(), ys.max())
    }

    companion object {
        val IDENTITY = FrameMapping(1f, 0f, 0f, 1f, 0f, 0f)

        /** android.graphics.Matrix.getValues order: scaleX, skewX, transX, skewY, scaleY, transY, persp... */
        fun fromMatrixValues(v: FloatArray) = FrameMapping(v[0], v[1], v[3], v[4], v[2], v[5])

        /** The whole frame scaled to fit the view and centred (ImageView FIT_CENTER). */
        fun fitCenter(frameW: Int, frameH: Int, viewW: Int, viewH: Int): FrameMapping {
            if (frameW <= 0 || frameH <= 0) return IDENTITY
            val s = min(viewW.toFloat() / frameW, viewH.toFloat() / frameH)
            return FrameMapping(s, 0f, 0f, s, (viewW - frameW * s) / 2f, (viewH - frameH * s) / 2f)
        }
    }
}
