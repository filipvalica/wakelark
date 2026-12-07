package app.wakelark.camera

/**
 * Picks the frames of a burst look ("look along the shelf"): the camera analysis stream offers
 * about three frames a second while the user pans, and up to [Config.maxKeep] go to the server in
 * one call. A frame is kept only when it is sharp (not under [Config.minSharpness], not under
 * [Config.minSharpRatio] of the sharpest seen, the same gate as watch mode) and distinct from
 * every frame already kept (FrameDistinct: slid onto each other, a quarter of the frame apart or no longer
 * the same scene). A phone held still keeps one frame, as a single look always did; a
 * blurred pan that keeps nothing falls back to the sharpest frame offered. Pure Kotlin, the
 * clock is passed in; [T] is the bitmap. Thresholds are first guesses to tune on a drive log.
 */
class BurstPicker<T>(private val startMs: Long, private val cfg: Config = Config()) {
    data class Config(
        val maxKeep: Int = 4,
        /** What makes a frame "another view" of every kept frame (FrameDistinct: slide and scene change, not raw pixel difference). */
        val distinct: FrameDistinct.Config = FrameDistinct.Config(),
        val minSharpness: Double = 5.0,
        val minSharpRatio: Double = 0.5,
        /** The most the burst waits, from [startMs]. */
        val windowMs: Long = 4_000L,
        /** Earliest a still phone ends the burst, and how long the view must have kept nothing new. */
        val minRunMs: Long = 1_500L,
        val stillMs: Long = 1_500L,
        /** False for a pan: the whole window is used, so a hold-still look ends at the done tone like a pan does. */
        val endsWhenStill: Boolean = true,
    )

    private class Kept<T>(val grid: LumaGrid, val frame: T)

    private val kept = ArrayList<Kept<T>>()
    private var sharpRef = 0.0
    private var bestScore = -1.0
    private var best: T? = null
    private var lastKeptAt = startMs

    val size: Int @Synchronized get() = kept.size
    val full: Boolean @Synchronized get() = kept.size >= cfg.maxKeep

    /** True when [frame] was kept. */
    @Synchronized
    fun offer(atMs: Long, sharpness: Double, grid: LumaGrid, frame: T): Boolean {
        if (sharpness > bestScore) { bestScore = sharpness; best = frame }
        sharpRef = maxOf(sharpness, sharpRef * 0.95)
        if (kept.size >= cfg.maxKeep) return false
        if (sharpness < cfg.minSharpness || sharpness < cfg.minSharpRatio * sharpRef) return false
        if (kept.any { !FrameDistinct.isNewView(grid, it.grid, cfg.distinct) }) return false
        kept += Kept(grid, frame)
        lastKeptAt = atMs
        return true
    }

    /** The burst is over: cap reached, the window used up, or the view held still after the first frame. */
    @Synchronized
    fun done(nowMs: Long): Boolean =
        kept.size >= cfg.maxKeep || nowMs - startMs >= cfg.windowMs ||
            (cfg.endsWhenStill && kept.isNotEmpty() && nowMs - startMs >= cfg.minRunMs && nowMs - lastKeptAt >= cfg.stillMs)

    /** The frames to send in order taken: those kept, else the single sharpest offered, else none. */
    @Synchronized
    fun result(): List<T> = if (kept.isNotEmpty()) kept.map { it.frame } else listOfNotNull(best)
}

/**
 * Which looks pan. "Look along the shelf", "take a look at this" and the like ask for a burst of
 * up to four seconds (cued by [BurstCues]: "Pan slowly" or a tone, a start tone, the whole window, a done tone); any other camera-mode question takes a
 * short one, so a phone swung across a shelf while asking still gets its frames, and a phone
 * held still sends one frame about a second sooner than the long burst would.
 */
object LookBurst {
    enum class Mode { PAN, QUICK }

    data class Plan(val mode: Mode, val config: BurstPicker.Config, val cue: Boolean)

    const val CUE_KEY = "pan"

    private val PAN = Regex(
        "\\b(?:look(?:ing)? (?:along|across|over|around|down|up|through)|scan|sweep|pan (?:along|across|over|the|slowly)|along the (?:shelf|shelves|aisle|row|rack|wall|counter|bench|street)|across the|" +
            "(?:take|have|get) a (?:look|peek)|look at (?:this|that|these|those)|what am i looking at)\\b",
        RegexOption.IGNORE_CASE,
    )

    fun plan(utterance: String): Plan =
        if (PAN.containsMatchIn(utterance)) Plan(Mode.PAN, BurstPicker.Config(endsWhenStill = false), cue = true)
        else Plan(Mode.QUICK, BurstPicker.Config(windowMs = 1_500L, minRunMs = 700L, stillMs = 700L), cue = false)
}

/** Tapping the frozen answer steps through a burst's pictures, then goes live. */
object FrameCycle {
    /** The next picture to show (counted from 1) after [current] of [count], or null to go back to the live view. */
    fun next(current: Int, count: Int): Int? = if (count > 1 && current < count) current + 1 else null
}

/**
 * The screenless "Hey Isaac, take a look at this": no camera screen, so the burst goes to the same
 * main-assistant turn a single photo does, as 1 to [MAX_FRAMES] attached pictures (no boxes).
 */
object PhotoBurst {
    const val MAX_FRAMES = 4

    /** The burst for a spoken photo command, or null for the single photo as before ("take a photo", a far target read by zoom). */
    fun plan(cmd: PhotoCommand, said: String): LookBurst.Plan? =
        if (cmd is PhotoCommand.Look && !cmd.target) LookBurst.plan(said) else null

    /** One size per request: the frames shaped like the first, in order. */
    fun <T> sameSizeAsFirst(frames: List<T>, width: (T) -> Int, height: (T) -> Int): List<T> {
        val first = frames.firstOrNull() ?: return emptyList()
        return frames.filter { width(it) == width(first) && height(it) == height(first) }
    }

    /** How many more pictures fit when [pending] are already waiting, up to [max]. */
    fun room(pending: Int, max: Int = MAX_FRAMES): Int = (max - pending).coerceAtLeast(0)
}
