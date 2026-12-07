package app.wakelark.wakeword

/**
 * Talk-over thresholds for one device. They used to be constants tuned on the phone mic: a Bluetooth
 * mic hears the same voice about 22 dB quieter, so with its own -44 dBFS floor it read "noisy" by itself and
 * its speech never cleared the minimum level (2026-11-05 drive: talk-over never fired on the car mic).
 * Calibration measures the quiet floor and the speech peak on the chosen mic; these follow from them.
 * Without a measurement the old constants apply.
 */
data class TalkOverTuning(
    /** [NoiseLevel] reads the surroundings as noisy when the median level reaches this. */
    val noiseHighDb: Float,
    /** [TalkOverGate] ignores anything below this voice-band level. */
    val minDb: Float,
    /** [TalkOverGate] wants speech this far above the running floor. */
    val aboveFloorDb: Float,
) {
    companion object {
        val DEFAULT = TalkOverTuning(NoiseLevel.HIGH_MEDIAN_DB, TalkOverGate.MIN_DB, TalkOverGate.ABOVE_FLOOR_DB)

        fun forMeasured(floorDb: Float?, speechPeakDb: Float?): TalkOverTuning {
            if (floorDb == null) return DEFAULT
            val noiseHigh = (floorDb + 12f).coerceIn(-60f, -35f)
            if (speechPeakDb == null) return DEFAULT.copy(noiseHighDb = noiseHigh)
            val above = ((speechPeakDb - floorDb) * 0.6f).coerceIn(8f, TalkOverGate.ABOVE_FLOOR_DB)
            val min = (floorDb + above).coerceIn(-55f, -30f)
            return TalkOverTuning(noiseHigh, min, above)
        }
    }
}
