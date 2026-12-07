package app.wakelark.wakeword

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin

/**
 * Band-pass for the human voice (300-3400 Hz): two biquads (RBJ), state kept across chunks.
 * Road rumble sits below 300 Hz, so it no longer counts as speech level.
 */
internal class VoiceBand(private val sampleRate: Int = 16_000) {
    private class Biquad(val b0: Double, val b1: Double, val b2: Double, val a1: Double, val a2: Double) {
        var x1 = 0.0; var x2 = 0.0; var y1 = 0.0; var y2 = 0.0
        fun step(x: Double): Double {
            val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1; x1 = x; y2 = y1; y1 = y
            return y
        }
    }
    private fun design(freq: Double, high: Boolean): Biquad {
        val w = 2 * PI * freq / sampleRate
        val alpha = sin(w) / (2 * 0.7071)
        val c = cos(w)
        val a0 = 1 + alpha
        val (b0, b1, b2) = if (high) Triple((1 + c) / 2, -(1 + c), (1 + c) / 2) else Triple((1 - c) / 2, 1 - c, (1 - c) / 2)
        return Biquad(b0 / a0, b1 / a0, b2 / a0, -2 * c / a0, (1 - alpha) / a0)
    }
    private val hp = design(300.0, true)
    private val lp = design(3400.0, false)

    /** Mean power of the band in dBFS (same scale as the broadband chunk level). */
    fun levelDb(samples: FloatArray, n: Int): Float {
        var sum = 0.0
        for (i in 0 until n) { val y = lp.step(hp.step(samples[i].toDouble())); sum += y * y }
        return (10 * log10(sum / n.coerceAtLeast(1) + 1e-12)).toFloat()
    }
}
