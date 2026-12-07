package app.wakelark.service

import app.wakelark.audio.Mic
import app.wakelark.util.AppLogger
import app.wakelark.wakeword.DeviceBook
import app.wakelark.wakeword.KwsWakeWordEngine
import app.wakelark.wakeword.MicPick
import app.wakelark.wakeword.WakeCalibration
import app.wakelark.wakeword.WakeGainBook

/**
 * Runs the guided wake calibration for the current listening setup: the spoken steps around
 * [WakeCalibration]. Asked by voice ("calibrate the wake word") or by the Devices page, it speaks the steps once,
 * lets the conversation end, and when the idle wake listener comes up measures five seconds of quiet and then the
 * phrase said five times.
 *
 * With a device connected the device's own mic is measured first and the phone mic second (the user keeps the
 * phone where it normally sits with this device), [MicPick] picks the mic (the device's unless the phone heard
 * clearly better), the gain is filed per mic ([WakeGainBook]) and the device's talk-over thresholds follow from the
 * measured floor and speech level ([app.wakelark.wakeword.TalkOverTuning]). With nothing connected only the phone
 * mic is measured.
 *
 * Voice only: nothing needs the screen. Not while driving: the card says "only when parked", and the
 * intro says it again. VoiceService only forwards three calls ([start], [onIdleArm], [onEvent]) and
 * supplies [Host].
 */
internal class WakeCalibrationRun(private val host: Host) {
    interface Host {
        fun engine(): KwsWakeWordEngine?
        fun phrase(): String
        fun now(): Long
        /** Speak [line] (also in the chat) and run [then] when it is done. */
        fun say(line: String, then: () -> Unit)
        fun cue(heard: Boolean)
        fun saveProfiles(text: String)
        /** The device book changed (calibration result); persist it. */
        fun saveDevices()
        /** The device in force now (the one with a mic first), or null for the phone alone. */
        fun connectedDevice(): DeviceBook.Connected?
        fun postDelayed(delayMs: Long, r: Runnable)
        fun cancelPost(r: Runnable)
    }

    companion object {
        /** quiet + speaking + the idle listener coming up; past this the run is dropped (per mic). */
        const val GIVE_UP_MS = WakeCalibration.SETTLE_MS + WakeCalibration.QUIET_MS + WakeCalibration.SPEAK_MS + 15_000L
        const val NEEDS_ON_DEVICE_LINE = "Calibration needs the on-device wake listener. Turn it on in Settings, Wake word."
        const val BUSY_LINE = "I am already calibrating."
        const val STOPPED_LINE = "Calibration stopped. Say calibrate the wake word to try again."
    }

    private var cal: WakeCalibration? = null
    val pending get() = cal != null

    /** The mics still to measure, in order, and the device they are for. */
    private var steps = ArrayDeque<Mic>()
    private var device: DeviceBook.Connected? = null
    private var devicePass: MicPick.Pass? = null
    private var currentMic: Mic = Mic.PHONE
    private var currentKey = "unknown"

    private val giveUp = Runnable {
        val c = cal ?: return@Runnable
        AppLogger.i("WakeCalibration", "Gave up: phase ${c.phase}, ${c.detections} heard")
        finishAll(c, stopped = true)
    }

    /** Speaks the steps. Returns false (after speaking why) when it cannot run. */
    fun start(): Boolean {
        if (cal != null) { host.say(BUSY_LINE) { }; return false }
        val kws = host.engine()
        if (kws == null) { host.say(NEEDS_ON_DEVICE_LINE) { }; return false }
        val c = WakeCalibration(host.phrase())
        cal = c
        device = host.connectedDevice()?.takeIf { it.hasMic }
        steps = ArrayDeque(if (device != null) listOf(Mic.DEVICE, Mic.PHONE) else listOf(Mic.PHONE))
        devicePass = null
        currentMic = steps.removeFirst()
        kws.micForce = currentMic
        AppLogger.i("WakeCalibration", "Starting for ${kws.routeKey}, device=${device?.id ?: "none"}, first mic ${currentMic.name.lowercase()}")
        host.say(device?.let { c.introWithDevice(it.name) } ?: c.intro()) { }
        // The conversation's end tone is the cue: the idle listener comes up right after it.
        host.postDelayed(GIVE_UP_MS * (if (device != null) 2 else 1), giveUp)
        return true
    }

    /** The idle wake listener has just been started: if a calibration is waiting, it begins now. */
    fun onIdleArm() {
        val c = cal ?: return
        val kws = host.engine() ?: return
        if (c.phase != WakeCalibration.Phase.WAITING) return
        kws.micForce = currentMic
        kws.onCalibration = { ev -> onEvent(ev) }
        kws.calibration = c
        c.begin(host.now())
        AppLogger.i("WakeCalibration", "Quiet part begins on ${kws.routeKey} (${currentMic.name.lowercase()} mic)")
    }

    fun onEvent(ev: WakeCalibration.Event) {
        val c = cal ?: return
        when (ev) {
            WakeCalibration.Event.SPEAK_STARTED -> { AppLogger.i("WakeCalibration", "Quiet floor measured, speaking part begins"); host.cue(heard = false) }
            WakeCalibration.Event.HEARD -> { AppLogger.i("WakeCalibration", "Heard ${c.detections} of ${WakeCalibration.TARGET_DETECTIONS}"); host.cue(heard = true) }
            WakeCalibration.Event.FINISHED -> onPassDone(c)
            else -> Unit
        }
    }

    private fun toPass(c: WakeCalibration, mic: Mic): MicPick.Pass? {
        val r = c.result ?: return null
        return MicPick.Pass(mic, r.floorDb, r.tries, r.detections, r.speechPeakDb, r.gainDb)
    }

    /** One mic is measured: file its gain, then either measure the next mic or decide. */
    private fun onPassDone(c: WakeCalibration) {
        val kws = host.engine()
        val key = kws?.routeKey ?: "unknown"
        val pass = toPass(c, currentMic)
        AppLogger.i("WakeCalibration", "${currentMic.name.lowercase()} mic on $key: heard ${c.detections}, tries ${pass?.tries}, floor ${pass?.floorDb}, peak ${pass?.speechPeakDb}, gain ${pass?.gainDb}")
        if (pass?.gainDb != null) {
            KwsWakeWordEngine.gains.setProfile(WakeGainBook.Profile(key, pass.gainDb, pass.floorDb, pass.speechPeakDb ?: pass.floorDb, host.now()))
            host.saveProfiles(KwsWakeWordEngine.gains.dump())
        }
        kws?.calibration = null
        kws?.onCalibration = null
        if (currentMic == Mic.DEVICE) devicePass = pass
        val next = steps.removeFirstOrNull()
        if (next == null) { finishAll(c, stopped = false, last = pass); return }
        // The second mic: a fresh state machine; it begins when the listener has come up again after the spoken step.
        val d = device
        val fresh = WakeCalibration(host.phrase())
        cal = fresh
        currentMic = next
        kws?.micForce = next
        host.say(MicPick.phoneStep(d?.name ?: "this device")) { }
    }

    private fun finishAll(c: WakeCalibration, stopped: Boolean, last: MicPick.Pass? = null) {
        host.cancelPost(giveUp)
        cal = null
        val kws = host.engine()
        val key = kws?.routeKey ?: "unknown"
        kws?.calibration = null
        kws?.onCalibration = null
        kws?.micForce = null
        if (stopped) { c.cancel(); devicePass = null; host.say(STOPPED_LINE) { }; return }
        val d = device
        val phonePass = if (currentMic == Mic.PHONE) last else null
        val dev = devicePass
        val pick = MicPick.pick(dev, phonePass)
        val id = d?.id ?: DeviceBook.PHONE_ID
        if (pick.mic != null && pick.chosen != null) {
            val chosen = pick.chosen
            KwsWakeWordEngine.devices.update(id) {
                it.copy(calibratedAtMs = host.now(), calibratedMic = if (d != null) pick.mic else null, micUsed = pick.mic,
                    noiseFloorDb = chosen.floorDb, speechPeakDb = chosen.speechPeakDb)
            }
            host.saveDevices()
        }
        AppLogger.i("WakeCalibration", "Done on $key for $id: pick=${pick.mic?.name?.lowercase()} (${pick.reason}), device ${dev?.snrDb}, phone ${phonePass?.snrDb}")
        devicePass = null
        host.say(MicPick.summary(pick, d?.name ?: "the phone")) { }
    }
}
