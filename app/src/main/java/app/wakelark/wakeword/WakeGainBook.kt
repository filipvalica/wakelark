package app.wakelark.wakeword

/**
 * What the wake listener has learned about each listening setup ([WakeRoute] key), kept between arms.
 * The automatic gain in front of the keyword model used to start at 0 dB on every arm and climb
 * by 5% a chunk, so a re-arm on a quiet Bluetooth mic spent its first seconds too quiet (2026-11-03: 231
 * of 235 arms on the headset mic, speech peaks -40 dBFS, 3 of 195 barge-in wakes heard).
 *
 * Two sources, newest first: the gain the last arm on this setup ended with (kept [ttlMs], then
 * forgotten, because a setup left alone for an hour is probably a different room), and the gain from a
 * guided calibration (kept until replaced). The mic used over a reply is echo-cancelled and hears the same
 * voice far quieter than the plain wake mic (2026-12-03: a wake at -50 dBFS over a reply, -29 dBFS idle), so
 * the gain an over-reply arm ends with is filed apart: one shared value started most over-reply arms about
 * 15 dB low and the next idle arm too high. Pure, so the rules are table-tested; the engine owns one
 * instance and Settings persists [dump] / [load].
 */
class WakeGainBook(private val ttlMs: Long = TTL_MS) {
    companion object {
        const val TTL_MS = 15 * 60_000L
        /** A gain learned over under 3 s of audio (the gain's own window) is a guess; do not carry it. */
        const val MIN_CHUNKS = 30
        const val MAX_PROFILES = 12
    }

    enum class Source { CARRIED, CARRIED_REPLY, CALIBRATED, DEFAULT }
    data class Start(val gainDb: Float, val source: Source)

    /** A calibration result: gain to start from, the quiet level and the median speech peak it was measured at. */
    data class Profile(val key: String, val gainDb: Float, val floorDb: Float, val speechPeakDb: Float, val atMs: Long)

    private val carried = HashMap<String, Pair<Float, Long>>()
    /** The same, for arms that listened over a reply (the echo-cancelled mic). */
    private val carriedReply = HashMap<String, Pair<Float, Long>>()
    private val profiles = LinkedHashMap<String, Profile>()

    /**
     * [overReply]: the arm listens over a reply. It starts from the last over-reply arm's gain; with none
     * it falls back to the plain wake mic's values, as every arm did before the two were filed apart.
     */
    @Synchronized fun startGain(key: String, nowMs: Long, overReply: Boolean = false): Start {
        if (overReply) carriedReply[key]?.let { (g, at) -> if (nowMs - at <= ttlMs) return Start(g, Source.CARRIED_REPLY) }
        carried[key]?.let { (g, at) -> if (nowMs - at <= ttlMs) return Start(g, Source.CARRIED) }
        profiles[key]?.let { return Start(it.gainDb, Source.CALIBRATED) }
        return Start(0f, Source.DEFAULT)
    }

    /** Called when an arm ends: [chunks] is how many 100 ms chunks the arm heard. */
    @Synchronized fun remember(key: String, gainDb: Float, chunks: Int, nowMs: Long, overReply: Boolean = false) {
        if (chunks < MIN_CHUNKS || gainDb.isNaN()) return
        (if (overReply) carriedReply else carried)[key] = gainDb to nowMs
    }

    @Synchronized fun setProfile(p: Profile) {
        profiles.remove(p.key)
        profiles[p.key] = p
        while (profiles.size > MAX_PROFILES) profiles.remove(profiles.keys.first())
        carried.remove(p.key)  // the fresh calibration beats an older carried value
        carriedReply.remove(p.key)
    }

    @Synchronized fun profile(key: String): Profile? = profiles[key]
    @Synchronized fun clearProfile(key: String) { profiles.remove(key) }
    @Synchronized fun profileKeys(): List<String> = profiles.keys.toList()

    /** What the Devices page shows as "learned gain" for a setup: the calibrated gain, else the newest carried one; null when none. */
    @Synchronized fun learnedDb(key: String): Float? = profiles[key]?.gainDb ?: carried[key]?.first

    /** Does [key] (`headset+uconnect`) belong to device [id]? Phone alone has keys with no output part. */
    private fun belongs(key: String, id: String): Boolean {
        val outs = key.split('+').drop(1)
        return if (id == DeviceBook.PHONE_ID) outs.isEmpty() else id in outs
    }

    /** "Reset" on the Devices page: forgets everything learned for [id], both mics. Returns how many setups were cleared. */
    @Synchronized fun clearDevice(id: String): Int {
        val keys = (profiles.keys + carried.keys + carriedReply.keys).filter { belongs(it, id) }.toSet()
        keys.forEach { profiles.remove(it); carried.remove(it); carriedReply.remove(it) }
        return keys.size
    }

    /** One profile per line, `key|gain|floor|peak|atMs`, for a single settings string. */
    @Synchronized fun dump(): String = profiles.values.joinToString("\n") {
        "${it.key}|${"%.1f".format(java.util.Locale.US, it.gainDb)}|${"%.1f".format(java.util.Locale.US, it.floorDb)}|" +
            "${"%.1f".format(java.util.Locale.US, it.speechPeakDb)}|${it.atMs}"
    }

    /** Replaces the profiles with [text] from [dump]; lines that do not parse are dropped. */
    @Synchronized fun load(text: String?) {
        profiles.clear()
        text.orEmpty().lineSequence().forEach { line ->
            val f = line.split('|')
            if (f.size != 5 || f[0].isBlank()) return@forEach
            val g = f[1].toFloatOrNull(); val fl = f[2].toFloatOrNull(); val pk = f[3].toFloatOrNull(); val at = f[4].toLongOrNull()
            if (g == null || fl == null || pk == null || at == null || g.isNaN() || g < 0f || g > 30f) return@forEach
            profiles[f[0]] = Profile(f[0], g, fl, pk, at)
        }
        while (profiles.size > MAX_PROFILES) profiles.remove(profiles.keys.first())
    }

    /** The log text for an arm: `Wake gain: phone+uconnect 6.0 dB (carried)`; over a reply `(carried, reply mic)` or, from the plain wake mic's value, `(carried from the wake mic, reply mic)`. */
    fun armLine(key: String, start: Start, overReply: Boolean = false): String {
        val src = when {
            start.source == Source.CARRIED_REPLY -> "carried"
            overReply && start.source == Source.CARRIED -> "carried from the wake mic"
            else -> start.source.name.lowercase()
        }
        return "Wake gain: $key ${"%.1f".format(java.util.Locale.US, start.gainDb)} dB ($src${if (overReply) ", reply mic" else ""})"
    }
}
