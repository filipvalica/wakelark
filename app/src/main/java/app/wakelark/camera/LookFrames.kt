package app.wakelark.camera

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Sizes for what is sent. A normal look is one frame fitted in 1024 x 768
 * (about 1,036 visual tokens), small enough that no server-side resize moves the model's pixel
 * coordinates. A close look, after the answer asked for "closer" or a crop, sends the full
 * frame at 768 x 576 and a 512 x 384 close-up cut from the full-resolution photo, so a small
 * label is read from real pixels rather than an enlarged preview frame. Portrait frames swap
 * the sides. Pure Kotlin.
 */
object LookFrames {
    data class Size(val w: Int, val h: Int)

    /** Where the close-up comes from on the full photo, and where it sits on the sent frame. */
    data class CropPlan(val source: Box, val onFrame: Box, val size: Size)

    fun fit(srcW: Int, srcH: Int, longSide: Int, shortSide: Int): Size {
        val (bw, bh) = if (srcW >= srcH) longSide to shortSide else shortSide to longSide
        val s = min(1.0, min(bw.toDouble() / srcW, bh.toDouble() / srcH))
        return Size(max(1, (srcW * s).roundToInt()), max(1, (srcH * s).roundToInt()))
    }

    fun main(srcW: Int, srcH: Int) = fit(srcW, srcH, 1024, 768)
    fun closeFull(srcW: Int, srcH: Int) = fit(srcW, srcH, 768, 576)

    /**
     * [crop] is on the frame the last answer was about ([prevW] x [prevH]); the new photo is
     * [srcW] x [srcH] and is sent at [sent]. The region is scaled across, padded by a tenth so
     * an approximate box still holds the label, widened to the close-up's 4:3 (or 3:4) shape and
     * kept inside the photo.
     */
    fun cropPlan(crop: Box, prevW: Int, prevH: Int, srcW: Int, srcH: Int, sent: Size): CropPlan {
        val sx = srcW.toFloat() / prevW
        val sy = srcH.toFloat() / prevH
        var w = crop.width * sx * 1.2f
        var h = crop.height * sy * 1.2f
        val cx = (crop.x1 + crop.x2) / 2f * sx
        val cy = (crop.y1 + crop.y2) / 2f * sy
        val out = if (srcW >= srcH) Size(512, 384) else Size(384, 512)
        val aspect = out.w.toFloat() / out.h
        if (w / h < aspect) w = h * aspect else h = w / aspect
        w = min(w, srcW.toFloat())
        h = min(h, srcH.toFloat())
        val x1 = (cx - w / 2f).coerceIn(0f, srcW - w)
        val y1 = (cy - h / 2f).coerceIn(0f, srcH - h)
        val source = Box(x1, y1, x1 + w, y1 + h)
        val fx = sent.w.toFloat() / srcW
        val fy = sent.h.toFloat() / srcH
        val onFrame = Box(source.x1 * fx, source.y1 * fy, source.x2 * fx, source.y2 * fy)
        val size = if (w < out.w && h < out.h) Size(w.roundToInt(), h.roundToInt()) else out
        return CropPlan(source, onFrame, size)
    }
}
