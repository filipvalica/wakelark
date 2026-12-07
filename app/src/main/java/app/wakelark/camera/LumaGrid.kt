package app.wakelark.camera

/**
 * Small luma pictures for the analysis stream. The camera hands over a
 * 1280 x 960 YUV frame a few times a second; the sharpness check, the change gate and the box
 * tracker all work on a tiny grid taken straight from its Y plane, never on a bitmap. Pure
 * Kotlin so the sampling, shrinking and turning are table-tested.
 */
class LumaGrid(val w: Int, val h: Int, val v: IntArray) {
    init { require(v.size >= w * h) { "grid is $w x $h but holds ${v.size}" } }

    operator fun get(x: Int, y: Int) = v[y * w + x]

    /** Area-averaged copy at [dw] x [dh] (each new cell is the mean of the cells it covers). */
    fun shrink(dw: Int, dh: Int): LumaGrid {
        if (dw == w && dh == h) return this
        val out = IntArray(dw * dh)
        for (y in 0 until dh) {
            val y0 = y * h / dh
            val y1 = maxOf(y0 + 1, (y + 1) * h / dh)
            for (x in 0 until dw) {
                val x0 = x * w / dw
                val x1 = maxOf(x0 + 1, (x + 1) * w / dw)
                var sum = 0
                for (yy in y0 until minOf(y1, h)) for (xx in x0 until minOf(x1, w)) sum += v[yy * w + xx]
                out[y * dw + x] = sum / ((minOf(y1, h) - y0) * (minOf(x1, w) - x0))
            }
        }
        return LumaGrid(dw, dh, out)
    }

    /** Turned clockwise by [degrees] (0, 90, 180 or 270), as ImageInfo.rotationDegrees counts, so a sensor frame becomes upright. */
    fun rotate(degrees: Int): LumaGrid {
        val d = ((degrees % 360) + 360) % 360
        if (d == 0) return this
        val out = IntArray(w * h)
        when (d) {
            90 -> for (y in 0 until h) for (x in 0 until w) out[x * h + (h - 1 - y)] = v[y * w + x]
            180 -> for (i in 0 until w * h) out[w * h - 1 - i] = v[i]
            270 -> for (y in 0 until h) for (x in 0 until w) out[(w - 1 - x) * h + y] = v[y * w + x]
            else -> return this
        }
        return if (d == 180) LumaGrid(w, h, out) else LumaGrid(h, w, out)
    }

    fun sharpness() = FrameSelector.laplacianVariance(v, w, h)

    companion object {
        /**
         * Samples a Y plane (row-major with [rowStride] and [pixelStride] bytes, as ImageProxy
         * gives it) down to about [gridW] columns by nearest cell. [byteAt] reads one byte as 0-255.
         */
        fun fromPlane(width: Int, height: Int, rowStride: Int, pixelStride: Int, limit: Int, gridW: Int, byteAt: (Int) -> Int): LumaGrid {
            val step = maxOf(1, width / gridW)
            val gw = width / step
            val gh = height / step
            val out = IntArray(gw * gh)
            for (y in 0 until gh) {
                val row = y * step * rowStride
                for (x in 0 until gw) {
                    val i = row + x * step * pixelStride
                    if (i < limit) out[y * gw + x] = byteAt(i)
                }
            }
            return LumaGrid(gw, gh, out)
        }

        /** Luma (BT.601) of packed ARGB pixels, e.g. from Bitmap.getPixels on a bitmap already shrunk to the grid size. */
        fun fromArgb(pixels: IntArray, w: Int, h: Int): LumaGrid {
            val out = IntArray(w * h)
            for (i in 0 until w * h) {
                val p = pixels[i]
                out[i] = (((p shr 16) and 0xff) * 299 + ((p shr 8) and 0xff) * 587 + (p and 0xff) * 114) / 1000
            }
            return LumaGrid(w, h, out)
        }

        /** Mean absolute difference between two equal-sized grids, 0 to 255. */
        fun meanAbsDiff(a: LumaGrid, b: LumaGrid): Double {
            if (a.w != b.w || a.h != b.h) return Double.MAX_VALUE
            var s = 0L
            val n = a.w * a.h
            for (i in 0 until n) s += kotlin.math.abs(a.v[i] - b.v[i])
            return s.toDouble() / n
        }
    }
}
