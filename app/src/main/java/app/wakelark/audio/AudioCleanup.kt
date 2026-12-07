package app.wakelark.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tanh

/**
 * Cleans the wake listener's audio before the keyword model hears it:
 *  - a high-pass filter at [cutoffHz] (2nd-order Butterworth) takes out road and engine
 *    rumble, which sits mostly below 200 Hz while speech carries little there;
 *  - level control lifts quiet speech (a phone in a dash mount, a soft voice) toward
 *    [TARGET_DB], up to [MAX_GAIN_DB], rising slowly and falling fast so a loud word is not
 *    clipped, with a soft limiter instead of hard clipping.
 *
 * Only the wake listener can use it: speech recognition runs in Google's recognizer, which
 * opens the microphone itself. Pure Kotlin, one instance per audio stream; a copy of this
 * code is benched against the keyword model in the project's wake bench.
 */
class AudioCleanup(
    private val highPass: Boolean = true,
    private val levelControl: Boolean = true,
    cutoffHz: Double = 120.0,
    sampleRate: Int = 16_000,
) {
    companion object {
        const val TARGET_DB = -24.0
        const val MAX_GAIN_DB = 18.0
        private const val ENV_FALL_DB = 0.6   // per 100 ms chunk: the peak follower falls 6 dB/s
        private const val GAIN_RISE_DB = 1.5  // per chunk
        private const val GAIN_FALL_DB = 6.0  // per chunk
    }

    private val b0: Double; private val b1: Double; private val b2: Double
    private val a1: Double; private val a2: Double
    private var x1 = 0.0; private var x2 = 0.0; private var y1 = 0.0; private var y2 = 0.0
    private var env = -90.0

    /** Gain being applied now, in dB, for the log. */
    var gainDb = 0.0
        private set

    init {
        val w0 = 2 * PI * cutoffHz / sampleRate
        val alpha = sin(w0) / (2 * 0.7071)
        val c = cos(w0)
        val a0 = 1 + alpha
        b0 = (1 + c) / 2 / a0; b1 = -(1 + c) / a0; b2 = b0
        a1 = -2 * c / a0; a2 = (1 - alpha) / a0
    }

    /** Processes [n] samples of [buf] (full scale -1..1) in place. Call once per ~100 ms chunk. */
    fun process(buf: FloatArray, n: Int = buf.size) {
        var sum = 0.0
        for (i in 0 until n) {
            var v = buf[i].toDouble()
            if (highPass) {
                val o = b0 * v + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
                x2 = x1; x1 = v; y2 = y1; y1 = o
                v = o
            }
            buf[i] = v.toFloat()
            sum += v * v
        }
        if (!levelControl || n == 0) return
        val db = 10 * log10(sum / n + 1e-12)
        env = maxOf(db, env - ENV_FALL_DB)
        val want = (TARGET_DB - env).coerceIn(0.0, MAX_GAIN_DB)
        gainDb += (want - gainDb).coerceIn(-GAIN_FALL_DB, GAIN_RISE_DB)
        val g = 10.0.pow(gainDb / 20)
        for (i in 0 until n) buf[i] = tanh(buf[i] * g).toFloat()
    }
}
