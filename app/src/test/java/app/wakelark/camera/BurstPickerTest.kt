package app.wakelark.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class BurstPickerTest {
    private val w = 64
    private val h = 48

    /** A distinct view per [seed]: independent noise, so two seeds differ by about 85 of 255. */
    private fun view(seed: Int) = LumaGrid(w, h, IntArray(w * h).also { val r = Random(seed); for (i in it.indices) it[i] = r.nextInt(256) })

    /** The same view with a little sensor noise. */
    private fun noisy(g: LumaGrid, seed: Int) = LumaGrid(w, h, IntArray(w * h) { (g.v[it] + Random(seed + it).nextInt(-2, 3)).coerceIn(0, 255) })

    private val SHARP = 120.0
    private val BLURRED = 2.0

    @Test
    fun aPhoneHeldStillKeepsOneFrame() {
        val p = BurstPicker<String>(0)
        val base = view(1)
        for (i in 0 until 12) p.offer(i * 333L, SHARP, noisy(base, i), "f$i")
        assertEquals(listOf("f0"), p.result())
        assertFalse(p.full)
    }

    @Test
    fun aQuickLookEndsEarlyOnAStillPhoneButAPanKeepsGoing() {
        val still = BurstPicker<String>(0)
        still.offer(0, SHARP, view(1), "a")
        assertFalse(still.done(1_000))
        assertFalse(still.done(1_400))
        assertTrue(still.done(1_600))   // 1.5 s with nothing new after the first frame
        val pan = BurstPicker<String>(0)
        pan.offer(0, SHARP, view(1), "a")
        pan.offer(1_400, SHARP, view(2), "b")
        assertFalse(pan.done(2_500))    // a new view at 1.4 s restarts the stillness count
        assertTrue(pan.done(2_950))
        assertTrue(BurstPicker<String>(0).done(4_000))   // nothing kept at all: the window still ends
        assertFalse(BurstPicker<String>(0).done(3_900))
    }

    @Test
    fun aSlowPanKeepsEachDistinctSharpViewUpToTheCap() {
        val p = BurstPicker<String>(0)
        val kept = (1..9).map { i -> p.offer(i * 333L, SHARP - i, view(10 + i), "f$i") }
        assertEquals(listOf(true, true, true, true), kept.take(4))
        assertEquals(listOf("f1", "f2", "f3", "f4"), p.result())
        assertTrue(p.full)
        assertTrue(p.done(1_400))
    }

    @Test
    fun aFastBlurryPanKeepsTheSharpStartAndNoneOfTheSmear() {
        val p = BurstPicker<String>(0)
        assertTrue(p.offer(0, 200.0, view(1), "start"))
        for (i in 1..8) assertFalse(p.offer(i * 333L, 40.0, view(1 + i), "smear$i"))   // under half of the sharpest seen
        assertEquals(listOf("start"), p.result())
    }

    @Test
    fun aPanBlurredFromTheStartFallsBackToTheSharpestFrameOffered() {
        val p = BurstPicker<String>(0)
        p.offer(0, 1.0, view(1), "a")
        p.offer(300, BLURRED + 1, view(2), "sharpest of a bad lot")
        p.offer(600, 1.5, view(3), "c")
        assertEquals(listOf("sharpest of a bad lot"), p.result())
        assertEquals(emptyList<String>(), BurstPicker<String>(0).result())
    }

    @Test
    fun repeatedFramesAreDedupedAgainstEveryKeptFrameNotJustTheLast() {
        val p = BurstPicker<String>(0)
        val a = view(1); val b = view(2)
        assertTrue(p.offer(0, SHARP, a, "a"))
        assertTrue(p.offer(300, SHARP, b, "b"))
        assertFalse(p.offer(600, SHARP, noisy(a, 7), "a again"))   // back to the first view
        assertFalse(p.offer(900, SHARP, noisy(b, 8), "b again"))
        assertTrue(p.offer(1_200, SHARP, view(3), "c"))
        assertEquals(listOf("a", "b", "c"), p.result())
        assertEquals(3, p.size)
    }

    @Test
    fun theCapIsConfigurable() {
        val p = BurstPicker<Int>(0, BurstPicker.Config(maxKeep = 2))
        for (i in 1..5) p.offer(i * 300L, SHARP, view(i), i)
        assertEquals(listOf(1, 2), p.result())
    }

    @Test
    fun panWordsGetALongBurstAndACue() {
        for (said in listOf("look along the shelf", "take a look at this", "Look across the aisle", "have a look at these cans", "scan the shelf", "what am i looking at")) {
            val plan = LookBurst.plan(said)
            assertEquals(said, LookBurst.Mode.PAN, plan.mode)
            assertTrue(plan.cue)
            assertEquals(4_000L, plan.config.windowMs)
            assertEquals(4, plan.config.maxKeep)
        }
    }

    @Test
    fun otherQuestionsGetAShortBurstWithNoCue() {
        for (said in listOf("which primer is best for galvanized brackets", "look", "", "is this the cheaper one", "what pan should i buy")) {
            val plan = LookBurst.plan(said)
            assertEquals(said, LookBurst.Mode.QUICK, plan.mode)
            assertFalse(plan.cue)
            assertTrue(plan.config.windowMs <= 1_500L && plan.config.stillMs <= 700L)
        }
    }

    @Test
    fun tappingAnswerStepsThroughTheFramesThenGoesLive() {
        assertEquals(2, FrameCycle.next(1, 3))
        assertEquals(3, FrameCycle.next(2, 3))
        assertNull(FrameCycle.next(3, 3))
        assertNull(FrameCycle.next(1, 1))
        assertNull(FrameCycle.next(1, 0))
    }

    @Test
    fun screenlessBurstOnlyForLooksAtSomethingNotPlainPhotosOrFarTargets() {
        val owner = PhotoCommand.parse("Hey Isaac, take a look at this")!!
        val plan = PhotoBurst.plan(owner, "Hey Isaac, take a look at this")!!
        assertEquals(LookBurst.Mode.PAN, plan.mode)
        assertTrue(plan.cue)
        assertEquals(4_000L, plan.config.windowMs)
        // A look that asks something is a short burst with no cue.
        val asking = PhotoCommand.parse("take a picture of this and tell me which one to get")!!
        val quick = PhotoBurst.plan(asking, "take a picture of this and tell me which one to get")!!
        assertEquals(LookBurst.Mode.QUICK, quick.mode)
        assertFalse(quick.cue)
        assertEquals(1_500L, quick.config.windowMs)
        // A plain photo and a far target (read by zoom) keep their single-shot paths.
        assertNull(PhotoBurst.plan(PhotoCommand.parse("take a photo")!!, "take a photo"))
        assertNull(PhotoBurst.plan(PhotoCommand.parse("take a picture of that license plate")!!, "take a picture of that license plate"))
    }

    @Test
    fun framesOfAnotherSizeAreDroppedAndOrderIsKept() {
        val sizes = listOf(1024 to 768, 768 to 1024, 1024 to 768, 1024 to 768)
        assertEquals(listOf(0, 2, 3), PhotoBurst.sameSizeAsFirst(sizes.indices.toList(), { sizes[it].first }, { sizes[it].second }))
        assertEquals(emptyList<Int>(), PhotoBurst.sameSizeAsFirst(emptyList<Int>(), { 0 }, { 0 }))
    }
}
