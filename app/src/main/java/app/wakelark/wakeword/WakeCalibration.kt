package app.wakelark.wakeword

/**
 * Guided wake calibration for one listening setup: five seconds of quiet, then the phrase said
 * five times. It measures two things the automatic gain cannot know up front: how loud this setup is
 * when nobody speaks, and how loud the speaker is when they say the phrase (a Bluetooth mic hears the
 * same voice 22 dB quieter than the phone mic, 2026-11-03). The result is a starting gain for the
 * setup's [WakeRoute] key, applied on every arm ([WakeGainBook]).
 *
 * It measures every speech burst in the speaking part, heard or not: the tries the model missed are
 * the ones that show how quiet the speaker really is. Pure state machine fed once per 100 ms chunk
 * by the listener; the service speaks the steps and the result.
 */
internal class WakeCalibration(
    /** The phrase as spoken in the prompts ("Hey Isaac", or the assistant's name). */
    private val phrase: String = "Hey Isaac",
    private val bursts: SpeechBursts = SpeechBursts(),
) {
    companion object {
        const val SETTLE_MS = 700L
        const val QUIET_MS = 5_000L
        const val SPEAK_SETTLE_MS = 800L
        const val HEARD_MUTE_MS = 1_200L
        const val SPEAK_MS = 45_000L
        const val TARGET_DETECTIONS = 5
        /** The same target the automatic gain aims for ([KwsWakeWordEngine.WakeGain.TARGET_DB]). */
        const val TARGET_DB = -20f
        const val MAX_GAIN_DB = 24f
        const val MIN_BURSTS_FOR_PROFILE = 3
    }

    enum class Phase { WAITING, SETTLE, QUIET, SPEAK, DONE }
    enum class Verdict { GOOD, WEAK, NOTHING_HEARD }

    data class Result(
        val floorDb: Float,
        val detections: Int,
        val tries: Int,
        val speechPeakDb: Float?,
        val gainDb: Float?,
        val verdict: Verdict,
    ) {
        val snrDb: Float? get() = speechPeakDb?.let { it - floorDb }
    }

    var phase = Phase.WAITING
        private set
    var result: Result? = null
        private set
    var detections = 0
        private set
    private var phaseStart = 0L
    private val quiet = ArrayList<Float>()
    private val peaks = ArrayList<Float>()
    /** Peaks of the hearings themselves; finish() falls back to these when burst detection found fewer bursts than hearings. */
    private val heardPeaks = ArrayList<Float>()
    private var muteUntil = 0L

    /** The listener is up on the setup: start the settle then the quiet part. Returns false when it already ran. */
    fun begin(nowMs: Long): Boolean {
        if (phase != Phase.WAITING) return false
        phase = Phase.SETTLE
        phaseStart = nowMs
        return true
    }

    val active get() = phase == Phase.SETTLE || phase == Phase.QUIET || phase == Phase.SPEAK

    /** What changed on this chunk, for the cue and the spoken prompt. */
    enum class Event { NONE, QUIET_STARTED, SPEAK_STARTED, HEARD, FINISHED }

    /**
     * One chunk: [rawDb] level of the chunk, [bandDb] voice-band level. The listener passes its own
     * chunk numbers through [chunkIndex] so bursts line up with its audio.
     */
    fun onChunk(chunkIndex: Long, rawDb: Float, bandDb: Float, nowMs: Long): Event {
        when (phase) {
            Phase.SETTLE -> if (nowMs - phaseStart >= SETTLE_MS) { phase = Phase.QUIET; phaseStart = nowMs; return Event.QUIET_STARTED }
            Phase.QUIET -> {
                quiet.add(rawDb)
                if (nowMs - phaseStart >= QUIET_MS) { phase = Phase.SPEAK; phaseStart = nowMs; muteUntil = nowMs + SPEAK_SETTLE_MS; return Event.SPEAK_STARTED }
            }
            Phase.SPEAK -> {
                // The cue that opens the part and the chirp after each hearing are on the mic: not tries.
                if (nowMs >= muteUntil) bursts.add(chunkIndex, bandDb, rawDb)?.let { peaks.add(it.peakDb) }
                if (nowMs - phaseStart >= SPEAK_MS) return finish()
            }
            else -> Unit
        }
        return Event.NONE
    }

    /** The wake phrase was heard while speaking; [peakDb] is the level of the phrase. */
    fun onDetection(peakDb: Float, nowMs: Long): Event {
        if (phase != Phase.SPEAK) return Event.NONE
        detections++
        muteUntil = nowMs + HEARD_MUTE_MS
        heardPeaks.add(peakDb)
        return if (detections >= TARGET_DETECTIONS) finish() else Event.HEARD
    }

    fun cancel() { phase = Phase.DONE; result = null }

    private fun finish(): Event {
        bursts.flush()?.let { peaks.add(it.peakDb) }
        phase = Phase.DONE
        val floor = median(quiet) ?: -90f
        // Every speech burst is a try. The model's hearings are a subset; when a burst was cut or merged, trust the larger count.
        val tries = maxOf(peaks.size, detections)
        val level = median(if (peaks.size >= detections && peaks.isNotEmpty()) peaks else heardPeaks)
        val enough = tries >= MIN_BURSTS_FOR_PROFILE && level != null
        val gain = if (enough) gainFor(level!!) else null
        val verdict = when {
            detections >= 4 -> Verdict.GOOD
            detections >= 1 -> Verdict.WEAK
            else -> Verdict.NOTHING_HEARD
        }
        result = Result(floor, detections, tries, if (enough) level else null, gain, verdict)
        return Event.FINISHED
    }

    /** Starting gain for speech that peaks at [speechPeakDb] (mean chunk power, dBFS). */
    fun gainFor(speechPeakDb: Float): Float = (TARGET_DB - speechPeakDb).coerceIn(0f, MAX_GAIN_DB)

    private fun median(v: List<Float>): Float? = if (v.isEmpty()) null else v.sorted()[v.size / 2]

    /** The spoken step before the listening part. */
    fun intro() = "Calibrating the wake word for this setup. Do this only when parked. After the tone, stay quiet for five seconds. " +
        "Then say $phrase five times, with a pause between each."

    /**
     * The first step when a device is connected: both mics are measured in turn, and the phone should be wherever
     * the user keeps it with this device, so the phone mic is judged where it will really be.
     */
    fun introWithDevice(deviceName: String) = "Calibrating the wake word for $deviceName. Do this only when parked. " +
        "Keep the phone where you normally keep it with $deviceName. First I test the mic of $deviceName, then the phone mic. " +
        "After the tone, stay quiet for five seconds. Then say $phrase five times, with a pause between each."

    /** The line spoken at the end; [setup] is [WakeRoute.spoken]. */
    fun summary(setup: String): String {
        val r = result ?: return "Calibration stopped."
        val gain = r.gainDb?.let { "${Math.round(it)} decibels" }
        return when (r.verdict) {
            Verdict.GOOD -> "Done. I heard you ${r.detections} times on $setup." + (gain?.let { " I set the starting gain to $it." } ?: "")
            Verdict.WEAK -> "I heard you ${r.detections} of ${r.tries} times on $setup." +
                (gain?.let { " I set the starting gain to $it." } ?: "") + " Try again closer to the mic or a little louder."
            Verdict.NOTHING_HEARD -> if (r.tries == 0) "I didn't hear anything. Check the microphone and try again."
                else "I heard ${r.tries} tries but the wake word did not trigger." + (gain?.let { " I set the starting gain to $it." } ?: "") + " Try again a little louder."
        }
    }
}
