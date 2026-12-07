package app.wakelark.util

import app.wakelark.api.AssistantApiClient
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoInputTest {

    @Test
    fun targetSize_capsLongSideAndNeverUpscales() {
        assertEquals(800 to 600, PendingAttachments.targetSize(800, 600))
        assertEquals(2576 to 1449, PendingAttachments.targetSize(4000, 2250))
        assertEquals(2576 to 1449, PendingAttachments.targetSize(3840, 2160))
    }

    /**
     * 2026-10-28 20:30:13: shelf photos went out at 1568x882 (about 1800 visual tokens) and the
     * assistant could not read the label text. A phone photo must now use the model's budget,
     * up to 4784 tokens, without going over it (the server would only scale it back down).
     */
    @Test
    fun targetSize_usesTheVisionTokenBudget() {
        for ((w, h) in listOf(4032 to 3024, 3024 to 4032, 4000 to 2250, 2250 to 4000, 4000 to 3000, 3000 to 3000, 8000 to 6000)) {
            val (tw, th) = PendingAttachments.targetSize(w, h)
            val tokens = PendingAttachments.visualTokens(tw, th)
            assertTrue("$w x $h -> $tw x $th = $tokens", tokens <= PendingAttachments.MAX_VISUAL_TOKENS)
            assertTrue("$w x $h -> $tw x $th = $tokens", tokens >= PendingAttachments.MAX_VISUAL_TOKENS * 9 / 10)
            assertTrue(maxOf(tw, th) <= PendingAttachments.MAX_LONG_SIDE)
            assertTrue("aspect kept", Math.abs(tw.toDouble() / th - w.toDouble() / h) < 0.01)
        }
        // A 12 MP 4:3 shot keeps well over the old 1568 px long side.
        assertTrue(PendingAttachments.targetSize(4032, 3024).first > 2100)
    }

    @Test
    fun buildInput_isPlainTextWithoutPhotos() {
        assertEquals("hello", AssistantApiClient.buildInput("hello", emptyList()))
    }

    @Test
    fun buildInput_usesArrayFormTheBridgeParses() {
        val arr = AssistantApiClient.buildInput("what is this", listOf(byteArrayOf(65, 66, 67))) as JSONArray
        val content = arr.getJSONObject(0).getJSONArray("content")
        assertEquals("input_text", content.getJSONObject(0).getString("type"))
        assertEquals("data:image/jpeg;base64,QUJD", content.getJSONObject(1).getString("image_url"))
    }

    /** A burst look attaches 1 to 4 frames to one turn: one image part each, in order; one image is the old shape. */
    @Test
    fun buildInput_carriesEveryBurstFrameInOrder() {
        val frames = listOf<ByteArray>(byteArrayOf(65), byteArrayOf(66), byteArrayOf(67), byteArrayOf(68))
        val content = (AssistantApiClient.buildInput("take a look at this", frames) as JSONArray).getJSONObject(0).getJSONArray("content")
        assertEquals(5, content.length())
        assertEquals("input_text", content.getJSONObject(0).getString("type"))
        assertEquals(listOf("QQ==", "Qg==", "Qw==", "RA=="), (1..4).map { content.getJSONObject(it).getString("image_url").substringAfter("base64,") })
        val one = (AssistantApiClient.buildInput("take a look at this", frames.take(1)) as JSONArray).getJSONObject(0).getJSONArray("content")
        assertEquals(2, one.length())
    }

    @Test
    fun burstAttachmentsHaveRoomForFourButAHandPickedSetStaysAtThree() {
        assertEquals(4, PendingAttachments.MAX_BURST)
        assertEquals(3, PendingAttachments.MAX_PHOTOS)
        assertEquals(4, app.wakelark.camera.PhotoBurst.room(0))
        assertEquals(2, app.wakelark.camera.PhotoBurst.room(2))
        assertEquals(0, app.wakelark.camera.PhotoBurst.room(4))
        assertEquals(0, app.wakelark.camera.PhotoBurst.room(7))
    }
}
