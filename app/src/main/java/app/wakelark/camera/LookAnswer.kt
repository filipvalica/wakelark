package app.wakelark.camera

import org.json.JSONArray
import org.json.JSONObject

/** A box in frame pixels; x1 < x2 and y1 < y2. Not android.graphics.RectF, so tests run on the JVM. */
data class Box(val x1: Float, val y1: Float, val x2: Float, val y2: Float) {
    val width get() = x2 - x1
    val height get() = y2 - y1
}

/** What a box means in the answer: the item to take, one to skip, or anything else (the default). */
enum class BoxRole {
    PICK, AVOID, OTHER;

    companion object {
        /** Unknown or missing values are [OTHER]. */
        fun of(s: String?): BoxRole = when (s?.trim()?.lowercase()) { "pick" -> PICK; "avoid" -> AVOID; else -> OTHER }
    }
}

data class LookBox(
    val label: String,
    val box: Box,
    val confidence: Float,
    val role: BoxRole = BoxRole.OTHER,
    /** Which picture of a burst look the box is on, counted from 1. */
    val frame: Int = 1,
) {
    /** Spec §3.6: under 0.5 the box is drawn dashed with a "?". */
    val unsure get() = confidence < UNSURE_BELOW
    val shownLabel get() = if (unsure) (if (label.isBlank()) "?" else "$label?") else label

    companion object {
        const val UNSURE_BELOW = 0.5f
    }
}

data class LookArrow(val fromX: Float, val fromY: Float, val toX: Float, val toY: Float)

/**
 * The look call's answer, checked again on the phone
 * against the frame it was asked about: the server validates too, but whatever reaches the
 * screen must be inside the picture. A box a little past the edge (the model's boxes are
 * approximate) is clamped; one well outside, back to front, or with a confidence outside 0 to 1
 * is dropped, and so is everything after the sixth. With no "say" there is no answer at all.
 */
data class LookAnswer(
    val say: String,
    val boxes: List<LookBox>,
    val arrow: LookArrow?,
    val request: String?,
    val crop: Box?,
    val frameW: Int,
    val frameH: Int,
    /** Watch mode: false when the glance found nothing worth saying; the answer then has no words and no drawing. */
    val speak: Boolean = true,
    /** Longer words for the chat, under the answer; never spoken. */
    val detail: String = "",
    /** How many pictures this answer is about: 1, or up to 4 for a burst look. */
    val frames: Int = 1,
    /** Phase 4: the next step of a task with several ("Now the second shelf."), said and shown after the answer; empty when there is none. */
    val next: String = "",
) {
    /** What is said and shown across the frame: the answer, then the next step when there is one. */
    val spokenText: String get() = if (next.isBlank()) say else "$say $next"

    /** What the chat shows for the answer: the spoken words, then the detail under them. */
    val chatText: String get() = if (detail.isBlank()) spokenText else "$spokenText\n\n$detail"

    /** The picture to show first: the one holding the pick, else the one with the surest box, else the first (counted from 1). */
    val frameToShow: Int get() = frameToShow(boxes, frames)

    /** The short instruction shown across the top of the frozen frame. */
    val banner: String? get() = when (request) {
        CLOSER -> "Move closer"
        HOLD_STILL -> "Hold still"
        TURN_LIGHT_ON -> "More light, please"
        else -> null
    }

    /** The picture was too blurred to answer from: worth another shot of the same view. */
    val blurred get() = request == HOLD_STILL

    /** The main assistant should answer this one; the look's own words are not used. */
    val handOff get() = request == ASK_ASSISTANT

    /**
     * Where the next frame zooms in: the crop asked for, or for "closer" without one, the box
     * the answer is most sure of (close look).
     */
    val nextCrop: Box? get() = if (request == ZOOM_TO) null else crop ?: if (request == CLOSER) boxes.maxByOrNull { it.confidence }?.box else null

    /** "zoom_to": the box of what to read, to zoom the camera toward (the crop asked for, else the surest box). */
    val zoomBox: Box? get() = if (request == ZOOM_TO) crop ?: boxes.maxByOrNull { it.confidence }?.box else null

    companion object {
        const val MAX_BOXES = 6
        const val DETAIL_MAX = 700
        const val NEXT_MAX = 100
        const val CLOSER = "closer"
        const val ASK_ASSISTANT = "ask_assistant"
        const val ZOOM_TO = "zoom_to"
        const val HOLD_STILL = "hold_still"
        const val TURN_LIGHT_ON = "turn_light_on"
        private val REQUESTS = setOf(CLOSER, HOLD_STILL, TURN_LIGHT_ON, ASK_ASSISTANT, ZOOM_TO)
        /** Up to this share of the frame past an edge counts as the model's imprecision, not a wrong box. */
        private const val EDGE_SLACK = 0.03f

        /** The picture a burst answer opens on (counted from 1): the pick's, else the surest box's, else the first. */
        fun frameToShow(boxes: List<LookBox>, frames: Int): Int {
            val b = boxes.firstOrNull { it.role == BoxRole.PICK } ?: boxes.maxByOrNull { it.confidence }
            return (b?.frame ?: 1).coerceIn(1, maxOf(frames, 1))
        }

        /**
         * [watch]: a glance that found nothing to say (`speak: false`) is a valid, silent answer.
         * [frames]: how many pictures were sent (a burst look); a box's frame is held inside 1..[frames].
         */
        fun parse(json: String, frameW: Int, frameH: Int, watch: Boolean = false, zoomed: Boolean = false, frames: Int = 1): LookAnswer? {
            val o = try { JSONObject(json) } catch (_: Exception) { return null }
            if (frameW <= 0 || frameH <= 0) return null
            if (watch && o.optBoolean("speak", true).not()) return LookAnswer("", emptyList(), null, null, null, frameW, frameH, speak = false)
            val say = o.optString("say", "").trim()
            if (say.isEmpty()) return null
            val boxes = mutableListOf<LookBox>()
            val arr = o.optJSONArray("boxes") ?: JSONArray()
            for (i in 0 until arr.length()) {
                if (boxes.size == MAX_BOXES) break
                val b = arr.optJSONObject(i) ?: continue
                val r = rect(b.optJSONArray("box"), frameW, frameH) ?: continue
                val c = b.optDouble("confidence", Double.NaN)
                if (c.isNaN() || c < 0.0 || c > 1.0) continue
                val fr = if (b.has("frame") && !b.isNull("frame")) b.optInt("frame", 1) else 1
                boxes += LookBox(b.optString("label", "").take(40), r, c.toFloat(),
                    BoxRole.of(if (b.isNull("role")) null else b.optString("role", "")), fr.coerceIn(1, maxOf(frames, 1)))
            }
            val arrow = o.optJSONObject("arrow")?.let { a ->
                val f = point(a.optJSONArray("from"), frameW, frameH)
                val t = point(a.optJSONArray("to"), frameW, frameH)
                if (f != null && t != null) LookArrow(f.first, f.second, t.first, t.second) else null
            }
            val request = if (o.isNull("request")) null else o.optString("request", "").takeIf { it in REQUESTS }
            val crop = rect(o.optJSONArray("crop"), frameW, frameH)
            // One extra round at most: a picture that is already zoomed never asks for another zoom, and a pan has no single view to zoom.
            val asked = if ((zoomed || frames > 1) && (request == ZOOM_TO || request == CLOSER)) null else request
            val detail = if (o.isNull("detail")) "" else o.optString("detail", "").trim().take(DETAIL_MAX)
            val next = if (o.isNull("next")) "" else o.optString("next", "").trim().take(NEXT_MAX)
            return LookAnswer(say, boxes, arrow, asked, if (asked != request) null else crop, frameW, frameH, detail = detail, frames = maxOf(frames, 1), next = next)
        }

        private fun clamp(v: Double, max: Int): Float? {
            val slack = max * EDGE_SLACK
            if (v.isNaN() || v < -slack || v > max + slack) return null
            return v.coerceIn(0.0, max.toDouble()).toFloat()
        }

        private fun rect(a: JSONArray?, w: Int, h: Int): Box? {
            if (a == null || a.length() != 4) return null
            val x1 = clamp(a.optDouble(0, Double.NaN), w) ?: return null
            val y1 = clamp(a.optDouble(1, Double.NaN), h) ?: return null
            val x2 = clamp(a.optDouble(2, Double.NaN), w) ?: return null
            val y2 = clamp(a.optDouble(3, Double.NaN), h) ?: return null
            if (x2 <= x1 || y2 <= y1) return null
            return Box(x1, y1, x2, y2)
        }

        private fun point(a: JSONArray?, w: Int, h: Int): Pair<Float, Float>? {
            if (a == null || a.length() != 2) return null
            val x = clamp(a.optDouble(0, Double.NaN), w) ?: return null
            val y = clamp(a.optDouble(1, Double.NaN), h) ?: return null
            return x to y
        }
    }
}
