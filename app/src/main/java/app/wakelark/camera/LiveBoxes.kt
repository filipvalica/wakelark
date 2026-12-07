package app.wakelark.camera

import kotlin.math.max
import kotlin.math.min

/**
 * Which tracker draws each box: the item's own patch match where it holds, the
 * scene's movement for the boxes it does not (flat, look-alike, or lost), nothing for a box the
 * movement carries off the frame. Pure, so the rule is table-tested.
 */
object LiveBoxes {
    /** [index] is the box's place in the answer; [box] is in grid cells; [fromScene] when the scene's movement placed it. */
    data class Placed(val index: Int, val box: Box, val fromScene: Boolean)

    /** [originals]: the answer's boxes in cells of the live grid ([gw] x [gh]), by index. */
    fun place(originals: List<Box>, patches: List<BoxTracker.Tracked>, scene: SceneTracker.Transform?, gw: Int, gh: Int): List<Placed> =
        originals.indices.mapNotNull { i ->
            val p = patches.firstOrNull { it.index == i && it.located }
            if (p != null) return@mapNotNull Placed(i, p.box, false)
            val moved = scene?.box(originals[i]) ?: return@mapNotNull null
            if (visibleShare(moved, gw, gh) < 0.5f) null else Placed(i, moved, true)
        }

    private fun visibleShare(b: Box, gw: Int, gh: Int): Float {
        val area = b.width * b.height
        if (area <= 0f) return 0f
        val w = min(b.x2, gw.toFloat()) - max(b.x1, 0f)
        val h = min(b.y2, gh.toFloat()) - max(b.y1, 0f)
        return if (w <= 0f || h <= 0f) 0f else w * h / area
    }
}
