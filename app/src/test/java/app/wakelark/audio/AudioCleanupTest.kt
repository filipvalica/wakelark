package app.wakelark.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

class AudioCleanupTest {
    private fun tone(hz: Double, amp: Double, chunk: Int) =
        FloatArray(1600) { i -> (amp * sin(2 * PI * hz * (chunk * 1600 + i) / 16_000)).toFloat() }

    private fun rmsDb(b: FloatArray) = 20 * log10(sqrt(b.sumOf { (it * it).toDouble() } / b.size) + 1e-12)

    /** Output level of a steady tone after the filter has settled. */
    private fun outDb(c: AudioCleanup, hz: Double, amp: Double, chunks: Int = 40): Double {
        var last = FloatArray(0)
        repeat(chunks) { k -> last = tone(hz, amp, k).also { c.process(it) } }
        return rmsDb(last)
    }

    @Test
    fun highPassCutsRumbleKeepsVoice() {
        val inDb = 20 * log10(0.1 / sqrt(2.0))
        assertEquals(inDb, outDb(AudioCleanup(levelControl = false), 1000.0, 0.1), 0.5)
        assertTrue(outDb(AudioCleanup(levelControl = false), 40.0, 0.1) < inDb - 15)
        val dc = FloatArray(1600) { 0.3f }
        val c = AudioCleanup(levelControl = false)
        repeat(20) { c.process(dc.copyOf()) }
        val out = dc.copyOf().also { c.process(it) }
        assertTrue(out.all { kotlin.math.abs(it) < 0.001f })
    }

    @Test
    fun levelControlLiftsQuietSpeechOnly() {
        // Quiet speech at about -43 dBFS is lifted the full 18 dB.
        val c = AudioCleanup(highPass = false)
        assertEquals(-43.0 + AudioCleanup.MAX_GAIN_DB, outDb(c, 1000.0, 0.01), 1.0)
        // Speech already at the target is left about where it is.
        val loud = AudioCleanup(highPass = false)
        assertEquals(-23.0, outDb(loud, 1000.0, 0.1), 1.0)
        // Nothing ever clips past full scale.
        val hot = tone(1000.0, 3.0, 0).also { AudioCleanup().process(it) }
        assertTrue(hot.all { it in -1f..1f })
    }
}
