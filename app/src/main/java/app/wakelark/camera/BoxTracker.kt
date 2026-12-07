package app.wakelark.camera

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Keeps the model's boxes on their items while the phone moves slowly, by
 * template matching on the small luma grid of the analysis stream. At answer time each box's
 * pixels are cut from the grid of the frame the answer was about; the first live frame is
 * searched whole to find where the item is now (the phone moved while the model thought), then
 * each following frame only near the last position. A zero-mean absolute difference makes it
 * indifferent to a change in brightness, and a patch with no texture, a match that is not clearly
 * better than the same item elsewhere (a shelf of identical bottles), or three misses in a row
 * is "lost": the screen then falls back to the frozen frame, which is always right. No scale or
 * rotation model: a slow walk-up is followed by refreshing the patch from each confident match.
 * Pure Kotlin on [LumaGrid]; boxes are in grid cells, the caller scales.
 */
class BoxTracker(private val cfg: Config = Config()) {
    data class Config(
        /** Standard deviation of the patch under which it has nothing to hold on to. */
        val minTexture: Double = 6.0,
        /**
         * A match is a hit when its zero-mean difference is under this share of the patch's own mean
         * deviation (what a wrong place would score), so a low-contrast scene is held to the same
         * standard as a contrasty one.
         */
        val acceptRatio: Double = 0.45,
        /** A second, separate place must score at least this much worse than the best for the first search to be trusted. */
        val distinctness: Double = 1.25,
        val radius: Int = 10,
        val minPatch: Int = 8,
        val lostAfterMisses: Int = 3,
    )

    private class Track(val index: Int, var x: Int, var y: Int, val pw: Int, val ph: Int, var tpl: IntArray) {
        var mad = meanDeviation(tpl)
        var located = false
        var misses = 0
        var lost = false
    }

    /** One tracked box in grid cells. [located]: found in a live frame, so [box] is where it is now. */
    data class Tracked(val index: Int, val box: Box, val located: Boolean, val lost: Boolean)

    private val tracks = ArrayList<Track>()

    val size get() = tracks.size
    val active get() = tracks.any { !it.lost }

    /** Cuts the patches out of [ref] (the answered frame's grid). Boxes that are too small or too flat are not tracked; returns how many are. */
    fun start(ref: LumaGrid, boxes: List<Box>): Int {
        tracks.clear()
        boxes.forEachIndexed { i, b ->
            val x = b.x1.roundToInt().coerceIn(0, ref.w - 1)
            val y = b.y1.roundToInt().coerceIn(0, ref.h - 1)
            val pw = minOf(b.width.roundToInt(), ref.w - x)
            val ph = minOf(b.height.roundToInt(), ref.h - y)
            if (pw < cfg.minPatch || ph < cfg.minPatch) return@forEachIndexed
            val tpl = cut(ref, x, y, pw, ph)
            if (std(tpl) < cfg.minTexture) return@forEachIndexed
            tracks += Track(i, x, y, pw, ph, tpl)
        }
        return tracks.size
    }

    fun clear() = tracks.clear()

    /** Follows every box into [cur]. Tracks not yet found get the whole-frame search; found ones a local search. */
    fun update(cur: LumaGrid): List<Tracked> {
        for (t in tracks) {
            if (t.lost) continue
            if (t.pw > cur.w || t.ph > cur.h) { t.lost = true; continue }
            val m = if (t.located) local(t, cur) else global(t, cur)
            val limit = cfg.acceptRatio * t.mad
            if (m != null && m.score <= limit) {
                t.x = m.x; t.y = m.y; t.located = true; t.misses = 0
                if (m.score < limit * 0.5) { t.tpl = cut(cur, t.x, t.y, t.pw, t.ph); t.mad = meanDeviation(t.tpl) }
            } else if (t.located) {
                if (++t.misses >= cfg.lostAfterMisses) t.lost = true
            }
        }
        return tracks.map { Tracked(it.index, Box(it.x.toFloat(), it.y.toFloat(), (it.x + it.pw).toFloat(), (it.y + it.ph).toFloat()), it.located && !it.lost, it.lost) }
    }

    private class Match(val x: Int, val y: Int, val score: Double)

    private fun local(t: Track, cur: LumaGrid): Match? {
        val x0 = (t.x - cfg.radius).coerceAtLeast(0)
        val y0 = (t.y - cfg.radius).coerceAtLeast(0)
        val x1 = (t.x + cfg.radius).coerceAtMost(cur.w - t.pw)
        val y1 = (t.y + cfg.radius).coerceAtMost(cur.h - t.ph)
        var best: Match? = null
        for (y in y0..y1) for (x in x0..x1) {
            val s = score(t, cur, x, y, stride(t))
            if (best == null || s < best.score) best = Match(x, y, s)
        }
        return best?.let { refine(t, cur, it) }
    }

    /** Whole frame, on a coarse step; trusted only when no separate place matches nearly as well. */
    private fun global(t: Track, cur: LumaGrid): Match? {
        val step = 2
        val xs = (0..cur.w - t.pw step step).toList()
        val ys = (0..cur.h - t.ph step step).toList()
        if (xs.isEmpty() || ys.isEmpty()) return null
        val scores = Array(ys.size) { DoubleArray(xs.size) }
        var bx = 0; var by = 0; var best = Double.MAX_VALUE
        for ((j, y) in ys.withIndex()) for ((i, x) in xs.withIndex()) {
            val s = score(t, cur, x, y, 2)
            scores[j][i] = s
            if (s < best) { best = s; bx = i; by = j }
        }
        // The best place away from the winner, then both at full resolution: on the coarse step a
        // look-alike can land between two samples and look much worse than it is.
        var secondScore = Double.MAX_VALUE; var sx = -1; var sy = -1
        for ((j, y) in ys.withIndex()) for ((i, x) in xs.withIndex()) {
            if (abs(x - xs[bx]) <= t.pw * 3 / 4 && abs(y - ys[by]) <= t.ph * 3 / 4) continue
            if (scores[j][i] < secondScore) { secondScore = scores[j][i]; sx = x; sy = y }
        }
        val first = refine(t, cur, Match(xs[bx], ys[by], best))
        if (sx >= 0) {
            val second = refine(t, cur, Match(sx, sy, secondScore))
            if (second.score < first.score * cfg.distinctness + 0.5) return null
        }
        return first
    }

    /** Full-resolution look at the cells around a coarse hit. */
    private fun refine(t: Track, cur: LumaGrid, m: Match): Match {
        var best = Match(m.x, m.y, score(t, cur, m.x, m.y, 1))
        for (y in (m.y - 2).coerceAtLeast(0)..(m.y + 2).coerceAtMost(cur.h - t.ph))
            for (x in (m.x - 2).coerceAtLeast(0)..(m.x + 2).coerceAtMost(cur.w - t.pw)) {
                val s = score(t, cur, x, y, 1)
                if (s < best.score) best = Match(x, y, s)
            }
        return best
    }

    private fun stride(t: Track) = if (t.pw * t.ph > 600) 2 else 1

    /** Zero-mean mean absolute difference of the template and the patch of [cur] at (x, y), sampling every [stride] cells. */
    private fun score(t: Track, cur: LumaGrid, x: Int, y: Int, stride: Int): Double {
        var tm = 0L; var cm = 0L; var n = 0
        var j = 0
        while (j < t.ph) {
            var i = 0
            while (i < t.pw) {
                tm += t.tpl[j * t.pw + i]; cm += cur.v[(y + j) * cur.w + x + i]; n++
                i += stride
            }
            j += stride
        }
        val tmean = tm.toDouble() / n
        val cmean = cm.toDouble() / n
        var sum = 0.0
        j = 0
        while (j < t.ph) {
            var i = 0
            while (i < t.pw) {
                sum += abs((t.tpl[j * t.pw + i] - tmean) - (cur.v[(y + j) * cur.w + x + i] - cmean))
                i += stride
            }
            j += stride
        }
        return sum / n
    }

    private fun cut(g: LumaGrid, x: Int, y: Int, pw: Int, ph: Int): IntArray {
        val out = IntArray(pw * ph)
        for (j in 0 until ph) for (i in 0 until pw) out[j * pw + i] = g.v[(y + j) * g.w + x + i]
        return out
    }

    private fun std(a: IntArray): Double {
        val m = a.average()
        return sqrt(a.sumOf { (it - m) * (it - m) } / a.size)
    }
}

private fun meanDeviation(a: IntArray): Double {
    val m = a.average()
    return a.sumOf { abs(it - m) } / a.size
}
