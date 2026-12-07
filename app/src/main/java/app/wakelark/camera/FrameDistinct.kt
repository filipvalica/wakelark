package app.wakelark.camera

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Whether two burst frames show different views. The first burst compared grids cell for
 * cell, so a hand-held phone that never moved far still read as four views: a shift of two cells and an
 * exposure change give a mean difference of 10 to 30. This compares the way a person would: slide one grid
 * over the other (at most half a frame either way), take the best overlap with brightness and contrast
 * removed, and call the frames the same view when that overlap matches and the slide is small. A pan is
 * "another view" once it has moved by [Config.minShift] of the frame, or when nothing lines up at all
 * (the scene changed). Real grids from the 2026-11-05 drive are the table test's fixtures. Pure Kotlin.
 */
object FrameDistinct {
    data class Config(
        /** The slide, as a fraction of the frame width or height, that counts as another view. */
        val minShift: Double = 0.25,
        /** Residual of the best overlap (normalised luma, 0 identical, about 1.1 unrelated) above which nothing lines up. */
        val sceneChange: Double = 0.5,
    )

    data class Match(val residual: Double, val dx: Int, val dy: Int, val w: Int, val h: Int) {
        val shift: Double get() = maxOf(abs(dx).toDouble() / w, abs(dy).toDouble() / h)
    }

    /** Searched on a grid about this wide; 64 x 48 grids are halved. */
    private const val SEARCH_W = 32

    fun isNewView(a: LumaGrid, b: LumaGrid, cfg: Config = Config()): Boolean {
        val m = best(a, b) ?: return true
        return m.residual > cfg.sceneChange || m.shift >= cfg.minShift
    }

    /** The best alignment of [b] on [a], or null when the sizes differ. Smaller slides win a tie. */
    fun best(a: LumaGrid, b: LumaGrid): Match? {
        if (a.w != b.w || a.h != b.h) return null
        val f = maxOf(1, a.w / SEARCH_W)
        val ga = a.shrink(a.w / f, a.h / f)
        val gb = b.shrink(b.w / f, b.h / f)
        val w = ga.w
        val h = ga.h
        val maxDx = w / 2
        val maxDy = h / 2
        var bestScore = Double.MAX_VALUE
        var out = Match(Double.MAX_VALUE, 0, 0, w, h)
        for (dy in -maxDy..maxDy) for (dx in -maxDx..maxDx) {
            val r = residual(ga, gb, dx, dy)
            val score = r + 0.002 * (abs(dx) + abs(dy))
            if (score < bestScore) { bestScore = score; out = Match(r, dx, dy, w, h) }
        }
        return out
    }

    /** Mean absolute difference of the two overlapping windows after each is scaled to zero mean and unit spread. */
    private fun residual(a: LumaGrid, b: LumaGrid, dx: Int, dy: Int): Double {
        val ow = a.w - abs(dx)
        val oh = a.h - abs(dy)
        val ax = maxOf(0, dx); val ay = maxOf(0, dy)
        val bx = maxOf(0, -dx); val by = maxOf(0, -dy)
        val n = ow * oh
        var sa = 0.0; var sb = 0.0; var qa = 0.0; var qb = 0.0
        for (y in 0 until oh) for (x in 0 until ow) {
            val p = a[ax + x, ay + y].toDouble(); val q = b[bx + x, by + y].toDouble()
            sa += p; sb += q; qa += p * p; qb += q * q
        }
        val ma = sa / n; val mb = sb / n
        val da = sqrt((qa / n - ma * ma).coerceAtLeast(0.0))
        val db = sqrt((qb / n - mb * mb).coerceAtLeast(0.0))
        val flatA = da < 1.0; val flatB = db < 1.0
        if (flatA && flatB) return 0.0
        if (flatA || flatB) return 1.2
        var s = 0.0
        for (y in 0 until oh) for (x in 0 until ow) {
            s += abs((a[ax + x, ay + y] - ma) / da - (b[bx + x, by + y] - mb) / db)
        }
        return s / n
    }
}
