package app.wakelark.wakeword

import app.wakelark.audio.Mic
import app.wakelark.audio.MicDecision
import app.wakelark.audio.MicOverride
import app.wakelark.audio.MicRule
import app.wakelark.audio.WakeFilterMode

/**
 * Every audio device that has connected: name, kind, first and last seen, the mic it used, when it was
 * calibrated and the choices made for it (mic override, mic gain, road-noise filter, keep the screen on while charging). One record per device
 * plus [PHONE_ID] for "Phone alone". The Settings, Wake word, Devices page edits it; the wake listener reads
 * it on every arm. Mic gain and the road-noise filter used to be two global settings; their stored values are
 * the defaults a new device starts with, and [migrate] copies them to every device known at the first run.
 *
 * Pure, persisted as one settings string ([dump] / [load]), so the rules are table-tested.
 */
class DeviceBook {
    companion object {
        const val PHONE_ID = "phone"
        const val DEFAULT_GAIN = 1.5f
        const val MIN_GAIN = 1.0f
        const val MAX_GAIN = 6.0f
        const val MAX_DEVICES = 20

        /** Same normalisation as [WakeRoute.key], so a device id matches the output part of a route key. */
        fun idOf(name: String): String =
            name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(40).ifEmpty { "device" }

        /** The devices named in the output part of the saved route keys (`headset+uconnect`), for the first-run migration. */
        fun idsFromRouteKeys(keys: List<String>): List<String> =
            keys.flatMap { k -> k.split('+').drop(1) }.filter { it.isNotBlank() }.distinct()

        private fun clean(s: String) = s.replace('|', ' ').replace('\n', ' ').trim()
    }

    data class Device(
        val id: String,
        val name: String,
        val kind: String = "",
        val firstSeenMs: Long = 0L,
        val lastSeenMs: Long = 0L,
        val override: MicOverride = MicOverride.AUTO,
        /** The mic used last time this device was set up, for the row. */
        val micUsed: Mic? = null,
        val calibratedAtMs: Long? = null,
        /** The mic the calibration picked (Auto follows it). */
        val calibratedMic: Mic? = null,
        val micGain: Float = DEFAULT_GAIN,
        val filter: WakeFilterMode = WakeFilterMode.AUTO,
        /** Quiet level and median speech peak measured on the chosen mic at calibration, for the talk-over thresholds. */
        val noiseFloorDb: Float? = null,
        val speechPeakDb: Float? = null,
        /** The "calibrate this device?" offer was made once. */
        val offered: Boolean = false,
        /** The last time the mic guard found this device's mic silent and moved to the phone mic, or null. */
        val silentAtMs: Long? = null,
        /** Keep the phone's screen on while it charges with this device connected (a car, a dock). Off by default. */
        val keepScreenOn: Boolean = false,
        /**
         * Private: messages (and later alerts) may be read aloud on this device; elsewhere they stay a silent notification
         * (request 2026-11-17). On by default for every device, which keeps what earlier builds did (any headset or car
         * link read them); the user switches it off for a car or speaker others hear. Phone alone is never private.
         */
        val privateAudio: Boolean = true,
        /** Voice mode stays on past the Sleep timer while the phone charges with this device connected (a car). Off by default. */
        val noSleepCharging: Boolean = false,
    ) {
        val isPhone get() = id == PHONE_ID
        val calibrated get() = calibratedAtMs != null
    }

    /** What a connected output looks like to the book. [hasMic]: an input with this device's name is offered. */
    data class Connected(val name: String, val kind: String, val hasMic: Boolean) {
        val id get() = idOf(name)
    }

    private val devices = LinkedHashMap<String, Device>()
    @Volatile var defaultGain = DEFAULT_GAIN
        private set
    @Volatile var defaultFilter = WakeFilterMode.AUTO
        private set

    /** The values a new device starts with: the old global mic gain and filter, as the user had set them. */
    @Synchronized fun setDefaults(gain: Float, filter: WakeFilterMode) {
        defaultGain = gain.coerceIn(MIN_GAIN, MAX_GAIN)
        defaultFilter = filter
    }

    @Synchronized fun all(): List<Device> = devices.values.toList()
    @Synchronized fun get(id: String): Device? = devices[id]
    @Synchronized fun isEmpty() = devices.isEmpty()

    /** Phone alone is always there, first. */
    @Synchronized fun ensurePhone(nowMs: Long) {
        if (PHONE_ID !in devices) {
            val fresh = LinkedHashMap<String, Device>()
            fresh[PHONE_ID] = Device(PHONE_ID, "Phone alone", "Phone", nowMs, nowMs, micGain = defaultGain, filter = defaultFilter)
            fresh.putAll(devices)
            devices.clear(); devices.putAll(fresh)
        }
    }

    /**
     * First run after the update: the old global mic gain and filter become every known device's own values.
     * [knownIds] are the devices the wake gain book already learned something about. Returns true when it changed anything.
     */
    @Synchronized fun migrate(gain: Float, filter: WakeFilterMode, knownIds: List<String>, nowMs: Long): Boolean {
        if (devices.isNotEmpty()) return false
        setDefaults(gain, filter)
        ensurePhone(nowMs)
        for (id in knownIds) if (id != PHONE_ID && id !in devices) {
            devices[id] = Device(id, id.replace('-', ' ').replaceFirstChar { it.uppercase() }, "", nowMs, nowMs, micGain = defaultGain, filter = defaultFilter)
        }
        return true
    }

    /**
     * These outputs are connected now. New devices are added with the defaults; known ones get a new last-seen time.
     * Returns the ids that were not in the book before.
     */
    @Synchronized fun seen(connected: List<Connected>, nowMs: Long): List<String> {
        ensurePhone(nowMs)
        val fresh = ArrayList<String>()
        for (c in connected) {
            val old = devices[c.id]
            if (old == null) {
                devices[c.id] = Device(c.id, clean(c.name).ifEmpty { c.id }, c.kind, nowMs, nowMs, micGain = defaultGain, filter = defaultFilter)
                fresh += c.id
            } else devices[c.id] = old.copy(lastSeenMs = nowMs, kind = c.kind.ifEmpty { old.kind })
        }
        evict()
        return fresh
    }

    private fun evict() {
        while (devices.size > MAX_DEVICES) {
            val oldest = devices.values.filter { !it.isPhone }.minByOrNull { it.lastSeenMs } ?: return
            devices.remove(oldest.id)
        }
    }

    @Synchronized fun update(id: String, f: (Device) -> Device) { devices[id]?.let { devices[id] = f(it) } }

    /**
     * The device the settings and the mic rule apply to now: a connected device that has a mic first, then any
     * connected device; null when nothing is connected (Phone alone).
     */
    fun primary(connected: List<Connected>): Connected? = connected.firstOrNull { it.hasMic } ?: connected.firstOrNull()

    /** The record in force now: the primary device's, or Phone alone. */
    @Synchronized fun current(connected: List<Connected>): Device =
        primary(connected)?.let { c -> devices[c.id] ?: Device(c.id, c.name, c.kind, micGain = defaultGain, filter = defaultFilter) }
            ?: devices[PHONE_ID] ?: Device(PHONE_ID, "Phone alone", "Phone", micGain = defaultGain, filter = defaultFilter)

    /** The first connected device the user asked to keep the screen on for while charging, or null. Phone alone never counts. */
    @Synchronized fun screenHoldDevice(connected: List<Connected>): Device? =
        connected.firstNotNullOfOrNull { c -> devices[c.id]?.takeIf { it.keepScreenOn && !it.isPhone } }

    /**
     * Whether something read aloud now would be heard only by the user: the device sound goes to (the primary connected one)
     * is marked private. Nothing connected means the phone's speaker, which is never private. Fails closed.
     */
    @Synchronized fun privateRoute(connected: List<Connected>): Device? =
        primary(connected)?.let { c -> devices[c.id] }?.takeIf { it.privateAudio && !it.isPhone }

    /** The first connected device that keeps voice mode on past the Sleep timer while charging, or null. */
    @Synchronized fun noSleepDevice(connected: List<Connected>): Device? =
        connected.firstNotNullOfOrNull { c -> devices[c.id]?.takeIf { it.noSleepCharging && !it.isPhone } }

    /** The mic rule's answer for [d] given what is connected. */
    fun decide(d: Device, connected: List<Connected>, silent: Boolean = false): MicDecision {
        val deviceMic = !d.isPhone && connected.any { it.id == d.id && it.hasMic }
        return MicRule.decide(d.override, deviceMic, d.calibratedMic, d.calibratedAtMs, silent)
    }

    /** Talk-over thresholds for [d]: from its calibration when it has one. */
    fun tuning(d: Device): TalkOverTuning = TalkOverTuning.forMeasured(d.noiseFloorDb, d.speechPeakDb)

    // -- persistence: header line with the defaults, then one line per device --

    @Synchronized fun dump(): String {
        val head = "#defaults|${fmt(defaultGain)}|${defaultFilter.name.lowercase()}"
        return (listOf(head) + devices.values.map { d ->
            listOf(d.id, clean(d.name), clean(d.kind), d.firstSeenMs, d.lastSeenMs, d.override.stored, d.micUsed?.name?.lowercase() ?: "-",
                d.calibratedAtMs ?: "-", d.calibratedMic?.name?.lowercase() ?: "-", fmt(d.micGain), d.filter.name.lowercase(),
                d.noiseFloorDb?.let { fmt(it) } ?: "-", d.speechPeakDb?.let { fmt(it) } ?: "-", if (d.offered) "1" else "0", d.silentAtMs ?: "-", if (d.keepScreenOn) "1" else "0", if (d.privateAudio) "1" else "0", if (d.noSleepCharging) "1" else "0").joinToString("|")
        }).joinToString("\n")
    }

    /** Replaces the book with [text] from [dump]; lines that do not parse are dropped. */
    @Synchronized fun load(text: String?) {
        devices.clear()
        for (line in text.orEmpty().lineSequence()) {
            val f = line.split('|')
            if (f[0] == "#defaults") {
                f.getOrNull(1)?.toFloatOrNull()?.let { defaultGain = it.coerceIn(MIN_GAIN, MAX_GAIN) }
                defaultFilter = WakeFilterMode.derive(f.getOrNull(2), false, false)
                continue
            }
            if (f.size < 14 || f[0].isBlank()) continue
            val first = f[3].toLongOrNull() ?: continue
            val last = f[4].toLongOrNull() ?: continue
            devices[f[0]] = Device(
                id = f[0], name = f[1], kind = f[2], firstSeenMs = first, lastSeenMs = last,
                override = MicOverride.of(f[5]), micUsed = mic(f[6]), calibratedAtMs = f[7].toLongOrNull(), calibratedMic = mic(f[8]),
                micGain = (f[9].toFloatOrNull() ?: defaultGain).coerceIn(MIN_GAIN, MAX_GAIN),
                filter = WakeFilterMode.derive(f[10], false, false),
                noiseFloorDb = f[11].toFloatOrNull(), speechPeakDb = f[12].toFloatOrNull(), offered = f[13] == "1",
                silentAtMs = f.getOrNull(14)?.toLongOrNull(),
                keepScreenOn = f.getOrNull(15) == "1",
                privateAudio = f.getOrNull(16) != "0",
                noSleepCharging = f.getOrNull(17) == "1",
            )
        }
        evict()
    }

    private fun mic(s: String): Mic? = Mic.entries.firstOrNull { it.name.equals(s, ignoreCase = true) }
    private fun fmt(v: Float) = "%.2f".format(java.util.Locale.US, v)
}
