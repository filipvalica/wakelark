package app.wakelark.camera

/**
 * Where a box's label chip goes. The chip used to sit above the box, or inside its top
 * edge when there was no room, so it covered the box it named and the neighbour above it (2026-11-05
 * 15:06). It now goes outside the box: above, then below, then to the left, then to the right; the first
 * spot that is inside the view and clear of every other box and every chip already placed. When none
 * is clear it takes the outside spot that overlaps least, and only a box that fills the whole view gets
 * a chip inside its top-left corner. Pure floats, no Android types.
 */
object LabelPlacement {
    data class R(val l: Float, val t: Float, val r: Float, val b: Float) {
        val w: Float get() = r - l
        val h: Float get() = b - t
        fun overlapArea(o: R): Float {
            val x = minOf(r, o.r) - maxOf(l, o.l)
            val y = minOf(b, o.b) - maxOf(t, o.t)
            return if (x > 0f && y > 0f) x * y else 0f
        }
    }

    /**
     * The chip rectangle for [box], [chipW] x [chipH], in a [viewW] x [viewH] view. [others] are the other boxes
     * and the chips already placed; [gap] is the space kept between box and chip.
     */
    fun place(box: R, chipW: Float, chipH: Float, viewW: Float, viewH: Float, others: List<R>, gap: Float = 2f): R {
        fun clampX(x: Float) = x.coerceIn(0f, (viewW - chipW).coerceAtLeast(0f))
        fun clampY(y: Float) = y.coerceIn(0f, (viewH - chipH).coerceAtLeast(0f))
        val candidates = listOf(
            R(clampX(box.l), box.t - gap - chipH, clampX(box.l) + chipW, box.t - gap),            // above
            R(clampX(box.l), box.b + gap, clampX(box.l) + chipW, box.b + gap + chipH),            // below
            R(box.l - gap - chipW, clampY(box.t), box.l - gap, clampY(box.t) + chipH),            // left
            R(box.r + gap, clampY(box.t), box.r + gap + chipW, clampY(box.t) + chipH),            // right
        )
        val fits = candidates.filter { it.l >= 0f && it.t >= 0f && it.r <= viewW && it.b <= viewH }
        fits.firstOrNull { c -> others.none { it.overlapArea(c) > 0f } }?.let { return it }
        // Nothing is clear: the outside spot that covers the least, or inside the corner when none is outside the view.
        fits.minByOrNull { c -> others.sumOf { it.overlapArea(c).toDouble() } }?.let { return it }
        return R(clampX(box.l), clampY(box.t), clampX(box.l) + chipW, clampY(box.t) + chipH)
    }
}
