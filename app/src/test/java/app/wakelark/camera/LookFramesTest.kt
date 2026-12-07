package app.wakelark.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LookFramesTest {
    @Test
    fun sentSizesFollowTheSpecAndOrientation() {
        assertEquals(LookFrames.Size(1024, 768), LookFrames.main(1280, 960))
        assertEquals(LookFrames.Size(768, 1024), LookFrames.main(960, 1280))
        assertEquals(LookFrames.Size(768, 576), LookFrames.closeFull(4000, 3000))
        assertEquals(LookFrames.Size(1024, 576), LookFrames.main(1920, 1080))   // 16:9 keeps its shape
        assertEquals(LookFrames.Size(640, 480), LookFrames.main(640, 480))      // never enlarged
    }

    @Test
    fun cropIsCarriedOntoTheFullPhotoPaddedAndFourByThree() {
        // Asked for [300, 250, 500, 375] on a 1024x768 frame; the close-up comes from a 4000x3000 photo.
        val sent = LookFrames.closeFull(4000, 3000)
        val p = LookFrames.cropPlan(Box(300f, 250f, 500f, 375f), 1024, 768, 4000, 3000, sent)
        val sx = 4000f / 1024
        assertEquals((400f * sx), (p.source.x1 + p.source.x2) / 2, 0.5f)       // same centre
        assertTrue(p.source.width >= 200 * sx * 1.2f - 0.5f)                    // padded
        assertEquals(4f / 3f, p.source.width / p.source.height, 0.001f)
        assertEquals(LookFrames.Size(512, 384), p.size)
        assertEquals(p.source.x1 * 768 / 4000, p.onFrame.x1, 0.01f)             // and where it is on the sent frame
        // A region smaller than the close-up is sent at its own size: enlarging adds no detail.
        val small = LookFrames.cropPlan(Box(400f, 300f, 500f, 375f), 1024, 768, 4000, 3000, sent)
        assertTrue(small.size.w < 512)
        assertEquals(4f / 3f, small.size.w.toFloat() / small.size.h, 0.01f)
    }

    @Test
    fun cropNearTheEdgeStaysInsideThePhoto() {
        val p = LookFrames.cropPlan(Box(990f, 740f, 1024f, 768f), 1024, 768, 4000, 3000, LookFrames.closeFull(4000, 3000))
        assertTrue(p.source.x1 >= 0f && p.source.x2 <= 4000f && p.source.y2 <= 3000f)
        val whole = LookFrames.cropPlan(Box(0f, 0f, 1024f, 768f), 1024, 768, 1280, 960, LookFrames.closeFull(1280, 960))
        assertEquals(Box(0f, 0f, 1280f, 960f), whole.source)
    }
}
