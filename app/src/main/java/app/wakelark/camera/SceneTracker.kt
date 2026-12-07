package app.wakelark.camera

import app.wakelark.util.AppLogger
import org.opencv.android.OpenCVLoader
import org.opencv.calib3d.Calib3d
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.MatOfDMatch
import org.opencv.core.MatOfFloat
import org.opencv.core.MatOfKeyPoint
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.features2d.DescriptorMatcher
import org.opencv.features2d.ORB
import org.opencv.imgproc.Imgproc
import org.opencv.video.Video
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Phase 4 (spec section 4): keeps boxes on their items when [BoxTracker]'s patch matching cannot,
 * as on a shelf of look-alike bottles or with six boxes on a bench. It follows the scene, not the
 * items, with OpenCV: corners found on the answered frame are followed into each live frame by
 * pyramidal Lucas-Kanade flow, a RANSAC homography turns them into one movement of the whole view
 * (shift, zoom, roll and tilt), and every box the answer drew is moved by it. When the flow loses
 * the view (a long move, a hand across the lens) ORB descriptors of the answered frame are matched
 * against the live one and a new homography is fitted, so the boxes come back without a new look.
 * A homography that is not a plausible view of a plane ([Homography.sane]) falls back to a
 * shift + zoom + roll fit, then to nothing. It works on a grid [TRACK_W] cells wide, about 4x the
 * pixels of the 160-wide change grid: ORB needs texture the small grid has already averaged away,
 * and at 320 x 240 flow plus a fit takes a few milliseconds on a mid phone, which holds 10 fps.
 * Boxes are in the caller's grid cells; the caller passes that grid's width to [start].
 */
class SceneTracker(private val cfg: Config = Config()) {
    data class Config(
        val corners: Int = 200,
        val orbFeatures: Int = 500,
        /** Lowe's ratio: the best ORB match must be this much closer than the second best. */
        val ratio: Float = 0.75f,
        /** RANSAC reprojection limit in tracker pixels. */
        val reprojPx: Double = 3.0,
        /** Below this many followed corners new ones are picked on the live frame. */
        val topUp: Int = 40,
        /** The view is given up after this many failed frames in a row (about 3 s at 10 fps); re-acquiring is tried meanwhile. */
        val lostAfter: Int = 30,
        val reacquireEvery: Int = 2,
    )

    /** The view's movement from the answered frame to a live one, in tracker pixels; [k] tracker pixels per box cell. */
    class Transform(val h: DoubleArray, val k: Double = 1.0, val inliers: Int = 0, val followed: Int = 0) {
        /** The box's four corners moved by the homography, as the rectangle around them; null when a corner cannot be mapped. */
        fun box(r: Box): Box? {
            var x1 = Double.MAX_VALUE; var y1 = Double.MAX_VALUE; var x2 = -Double.MAX_VALUE; var y2 = -Double.MAX_VALUE
            for ((x, y) in listOf(r.x1 to r.y1, r.x2 to r.y1, r.x2 to r.y2, r.x1 to r.y2)) {
                val p = Homography.map(h, x * k, y * k) ?: return null
                x1 = min(x1, p[0] / k); x2 = max(x2, p[0] / k); y1 = min(y1, p[1] / k); y2 = max(y2, p[1] / k)
            }
            return Box(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat())
        }
    }

    private class Fit(val h: DoubleArray, val from: List<Point>, val to: List<Point>)

    private var refW = 0
    private var refH = 0
    private var k = 1.0
    private var refDesc: Mat? = null
    private var refKp: List<Point> = emptyList()
    /** The followed corners: where each sits in the answered frame, and where it is in [prevGray]. */
    private var refPts: List<Point> = emptyList()
    private var curPts: List<Point> = emptyList()
    private var prevGray: Mat? = null
    private var misses = 0
    private val orb by lazy { ORB.create(cfg.orbFeatures) }
    private val noMask by lazy { Mat() }
    private val matcher by lazy { DescriptorMatcher.create(DescriptorMatcher.BRUTEFORCE_HAMMING) }

    /** Frames the view was found again by descriptor matching, since [start]. */
    var reacquired = 0; private set
    val size get() = refPts.size
    /** Nothing to follow, or too many frames in a row could not be fitted: the caller falls back to the frozen frame. */
    val lost get() = (refPts.isEmpty() && refKp.isEmpty()) || misses >= cfg.lostAfter

    fun clear() {
        refDesc?.release(); refDesc = null; prevGray?.release(); prevGray = null
        refKp = emptyList(); refPts = emptyList(); curPts = emptyList(); misses = 0; reacquired = 0
    }

    /** Picks corners and ORB features on [ref] (the answered frame at tracker size); [boxGridW] is the width of the grid the boxes are in. Returns the corners found. */
    fun start(ref: LumaGrid, boxGridW: Int): Int {
        clear()
        if (!ready) return 0
        refW = ref.w; refH = ref.h; k = ref.w.toDouble() / boxGridW
        val gray = gray(ref)
        val kp = MatOfKeyPoint(); val desc = Mat()
        orb.detectAndCompute(gray, noMask, kp, desc)
        refKp = kp.toArray().map { it.pt }; refDesc = desc
        refPts = corners(gray, emptyList()); curPts = refPts
        prevGray = gray
        kp.release()
        return refPts.size
    }

    /** The movement of the view from the answered frame to [cur], or null when it cannot be told. */
    fun update(cur: LumaGrid): Transform? {
        if (refPts.isEmpty() && refKp.isEmpty()) return null
        val gray = gray(cur)
        var kept = false
        try {
            var fit = follow(gray)
            if (fit == null && misses % cfg.reacquireEvery == 0) fit = reacquire(gray)?.also { reacquired++ }
            if (fit == null) { misses++; return null }
            misses = 0
            refPts = fit.from; curPts = fit.to
            if (curPts.size < cfg.topUp) topUp(gray, fit.h)
            prevGray?.release(); prevGray = gray; kept = true
            return Transform(fit.h, k, fit.from.size, fit.from.size)
        } catch (e: Exception) {
            AppLogger.w("SceneTracker", "update failed: ${e.message}")
            misses++
            return null
        } finally { if (!kept) gray.release() }
    }

    /** Flow from the last good frame; the homography of the corners that were followed. */
    private fun follow(gray: Mat): Fit? {
        val prev = prevGray ?: return null
        if (curPts.size < MIN_POINTS) return null
        val p0 = pts(curPts); val p1 = MatOfPoint2f(); val st = MatOfByte(); val er = MatOfFloat()
        try {
            Video.calcOpticalFlowPyrLK(prev, gray, p0, p1, st, er, Size(21.0, 21.0), 3)
            val to = p1.toArray(); val ok = st.toArray()
            val idx = to.indices.filter { ok[it].toInt() != 0 }
            if (idx.size < MIN_POINTS) return null
            return fit(idx.map { refPts[it] }, idx.map { to[it] })
        } finally { p0.release(); p1.release(); st.release(); er.release() }
    }

    /** ORB descriptors of the answered frame against the live frame, ratio test, then a homography. */
    private fun reacquire(gray: Mat): Fit? {
        val rd = refDesc ?: return null
        if (rd.rows() < MIN_POINTS) return null
        val kp = MatOfKeyPoint(); val desc = Mat(); val knn = ArrayList<MatOfDMatch>()
        try {
            orb.detectAndCompute(gray, noMask, kp, desc)
            if (desc.rows() < MIN_POINTS) return null
            matcher.knnMatch(desc, rd, knn, 2)
            val live = kp.toArray()
            val from = ArrayList<Point>(); val to = ArrayList<Point>()
            for (m in knn) {
                val d = m.toArray()
                if (d.size == 2 && d[0].distance < cfg.ratio * d[1].distance) { from += refKp[d[0].trainIdx]; to += live[d[0].queryIdx].pt }
            }
            return if (from.size < MIN_POINTS) null else fit(from, to)
        } finally { kp.release(); desc.release(); knn.forEach { it.release() } }
    }

    /** A homography by RANSAC, or when it is not a plausible view, a shift + zoom + roll; the inlier pairs ride along. */
    private fun fit(from: List<Point>, to: List<Point>): Fit? {
        val a = pts(from); val b = pts(to); val mask = Mat()
        try {
            for (full in booleanArrayOf(true, false)) {
                val m = if (full) Calib3d.findHomography(a, b, Calib3d.RANSAC, cfg.reprojPx, mask)
                    else Calib3d.estimateAffinePartial2D(a, b, mask, Calib3d.RANSAC, cfg.reprojPx)
                if (m.empty() || mask.rows() != from.size) { m.release(); continue }
                val v = DoubleArray(m.rows() * m.cols()); m.get(0, 0, v); m.release()
                val h = if (v.size == 9) v else doubleArrayOf(v[0], v[1], v[2], v[3], v[4], v[5], 0.0, 0.0, 1.0)
                val flags = ByteArray(from.size); mask.get(0, 0, flags)
                val keep = from.indices.filter { flags[it].toInt() != 0 }
                if (Homography.sane(h, refW, refH, keep.size, from.size)) return Fit(Homography.normalize(h), keep.map { from[it] }, keep.map { to[it] })
            }
            return null
        } finally { a.release(); b.release(); mask.release() }
    }

    /** Corners of [gray] not within 8 px of [near]. */
    private fun corners(gray: Mat, near: List<Point>): List<Point> {
        val c = MatOfPoint()
        try {
            Imgproc.goodFeaturesToTrack(gray, c, cfg.corners, 0.01, 8.0)
            return c.toArray().filter { p -> near.none { hypot(it.x - p.x, it.y - p.y) < 8.0 } }
        } finally { c.release() }
    }

    /** New corners on the live frame join the followed set; their place in the answered frame is read back through the homography. */
    private fun topUp(gray: Mat, h: DoubleArray) {
        val inv = Homography.invert(h) ?: return
        val add = corners(gray, curPts).take(cfg.corners)
        val ref = ArrayList(refPts); val cur = ArrayList(curPts)
        for (p in add) { val r = Homography.map(inv, p.x, p.y) ?: continue; ref += Point(r[0], r[1]); cur += p }
        refPts = ref; curPts = cur
    }

    private fun gray(g: LumaGrid) = Mat(g.h, g.w, CvType.CV_8UC1).also { it.put(0, 0, ByteArray(g.w * g.h) { i -> g.v[i].toByte() }) }

    private fun pts(l: List<Point>) = MatOfPoint2f().also { it.fromList(l) }

    companion object {
        /** Width of the grid the tracker works on (the caller makes it). */
        const val TRACK_W = 320
        private const val MIN_POINTS = 8

        /** OpenCV's native library, loaded once. A phone where it will not load gets no scene tracking, never a crash. */
        val ready: Boolean by lazy {
            val ok = try { OpenCVLoader.initLocal() } catch (e: Throwable) { false }
            if (ok) AppLogger.i("SceneTracker", "OpenCV ${Core.VERSION} loaded") else AppLogger.e("SceneTracker", "OpenCV failed to load: scene tracking off, boxes fall back to the frozen frame", null)
            ok
        }
    }
}

/** Pure 3 x 3 homography helpers (row-major), so the plausibility rule and the box math are tested on the JVM, where OpenCV's native library is not. */
object Homography {
    const val MIN_INLIERS = 10
    const val MIN_SHARE = 0.4
    /** A frame mapped by the view's movement may grow or shrink by this much in area, not more. */
    const val MIN_AREA = 0.25
    const val MAX_AREA = 4.0

    fun map(h: DoubleArray, x: Double, y: Double): DoubleArray? {
        val w = h[6] * x + h[7] * y + h[8]
        if (w < 1e-9) return null
        return doubleArrayOf((h[0] * x + h[1] * y + h[2]) / w, (h[3] * x + h[4] * y + h[5]) / w)
    }

    fun normalize(h: DoubleArray) = if (h[8] != 0.0 && h[8] != 1.0) DoubleArray(9) { h[it] / h[8] } else h

    fun invert(h: DoubleArray): DoubleArray? {
        val c = doubleArrayOf(
            h[4] * h[8] - h[5] * h[7], h[2] * h[7] - h[1] * h[8], h[1] * h[5] - h[2] * h[4],
            h[5] * h[6] - h[3] * h[8], h[0] * h[8] - h[2] * h[6], h[2] * h[3] - h[0] * h[5],
            h[3] * h[7] - h[4] * h[6], h[1] * h[6] - h[0] * h[7], h[0] * h[4] - h[1] * h[3])
        val det = h[0] * c[0] + h[1] * c[3] + h[2] * c[6]
        return if (kotlin.math.abs(det) < 1e-12) null else DoubleArray(9) { c[it] / det }
    }

    /**
     * Whether [h] is a believable view of a plane for a [w] x [h] frame: enough of the points agree
     * ([inliers] of [total]), the frame's corners stay in front of the camera, keep their order
     * (no mirror, no bow tie, no fold) and the area stays within [MIN_AREA]..[MAX_AREA].
     */
    fun sane(h: DoubleArray, w: Int, hh: Int, inliers: Int, total: Int): Boolean {
        if (inliers < MIN_INLIERS || inliers < MIN_SHARE * total) return false
        val c = listOf(0.0 to 0.0, w.toDouble() to 0.0, w.toDouble() to hh.toDouble(), 0.0 to hh.toDouble()).map { map(h, it.first, it.second) ?: return false }
        var area = 0.0
        for (i in 0..3) {
            val a = c[i]; val b = c[(i + 1) % 4]; val d = c[(i + 2) % 4]
            if ((b[0] - a[0]) * (d[1] - b[1]) - (b[1] - a[1]) * (d[0] - b[0]) <= 0) return false
            area += a[0] * b[1] - b[0] * a[1]
        }
        return area / 2 / (w.toDouble() * hh) in MIN_AREA..MAX_AREA
    }
}
