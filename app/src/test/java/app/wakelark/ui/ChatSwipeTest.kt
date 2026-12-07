package app.wakelark.ui

import app.wakelark.ui.ChatSwipe.Go
import org.junit.Assert.*
import org.junit.Test

class ChatSwipeTest {
    private val w = 1080f
    private val d = 2f
    private fun swipe(x0: Float, y0: Float, x1: Float, y1: Float, ms: Long = 200L) = ChatSwipe.decide(x0, y0, x1, y1, ms, w, d)

    @Test fun fingerRightOrLeft() {
        assertEquals(Go.RIGHT, swipe(200f, 800f, 600f, 820f))
        assertEquals(Go.LEFT, swipe(800f, 800f, 400f, 780f))
    }

    @Test fun edgeStartsAndSlowDragsAcrossTheScreenCount() {
        // 2026-11-17 21:24, density 3 on a 360 dp screen: each of these was missed by v65.
        assertEquals(Go.LEFT, ChatSwipe.decide(1062f, 800f, 96f, 842f, 206L, w, 3f))    // from x=354 dp, 322 dp left
        assertEquals(Go.RIGHT, ChatSwipe.decide(51f, 800f, 1032f, 800f, 532L, w, 3f))   // from x=17 dp, 327 dp right
        assertEquals(Go.RIGHT, ChatSwipe.decide(78f, 800f, 1023f, 752f, 1108L, w, 3f))  // a 1.1 s drag, 315 dp
    }

    @Test fun looserThanBefore() {
        // Each of these was missed by the v64 thresholds (90 dp, 300 dp/s, 0.6 s, 2x horizontal).
        assertEquals(Go.RIGHT, swipe(200f, 800f, 340f, 800f))          // 70 dp
        assertEquals(Go.RIGHT, swipe(200f, 800f, 600f, 800f, 800L))    // 200 dp in 0.8 s
        assertEquals(Go.LEFT, swipe(800f, 800f, 500f, 920f))           // 150 dp across, 60 dp down
    }

    @Test fun shortSlowOrDiagonalSwipesAreIgnored() {
        assertNull(swipe(300f, 800f, 380f, 800f))            // 40 dp
        assertNull(swipe(200f, 800f, 600f, 800f, 1200L))      // a slow drag of 200 dp on a 540 dp screen: under 40%
        assertNull(swipe(200f, 800f, 340f, 800f, 500L))       // 70 dp in 0.5 s: too slow
        assertNull(swipe(200f, 800f, 600f, 1100f))            // mostly vertical
    }
}
