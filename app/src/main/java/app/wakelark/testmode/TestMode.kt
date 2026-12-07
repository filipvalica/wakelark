package app.wakelark.testmode

import android.os.Handler
import android.os.Looper
import app.wakelark.settings.SettingsManager
import app.wakelark.util.AppLogger

/**
 * Test mode for the desk test rig: a label, a run id and a readout. It changes nothing about how the app listens,
 * hears, waits or speaks. Only adb turns it on (TestModeReceiver); it lives in memory and ends after 30 minutes
 * or with the app process.
 */
object TestMode {
    private const val TAG = "TestMode"
    private val state = TestModeState()
    private val main by lazy { Handler(Looper.getMainLooper()) }

    /** The main screen sets this while it is visible, to redraw the TEST label (and re-read voice mode, chat). */
    @Volatile var screenListener: (() -> Unit)? = null

    private val expiry by lazy { Runnable { if (state.expireIfDue(now())) { AppLogger.i(TAG, "Test mode off (auto-off after 30 minutes)"); ended() } } }

    /** Set by [on]: test mode's end puts the owner's conversation back, and the expiry has no context of its own. */
    @Volatile private var app: android.content.Context? = null

    private fun now() = System.currentTimeMillis()

    /** The run id while test mode is on, else null. Safe to call from any thread. */
    fun runId(): String? = state.run(now())

    fun remainingMs(): Long = state.remainingMs(now())

    fun lastResult(): String = state.lastResult

    /**
     * The owner's word (2026-11-22 14:15): the desk rig may count as private for replies read aloud, if the run says so
     * out loud first so he can close the door. Set by adb `private-on` only while test mode is on; cleared when test
     * mode comes on for a new run and when it ends, and it lives in memory, so it never outlasts the run or the process.
     */
    @Volatile private var privateFlag = false
    /** Also false once the run has ended by the clock: the auto-off Runnable can be late while the phone sleeps. */
    val privateSpeaker: Boolean get() = privateFlag && runId() != null

    fun privateOn() { if (runId() != null) { privateFlag = true; AppLogger.i(TAG, "Test mode: the speaker counts as private until test mode ends") } }

    fun on(context: android.content.Context, runId: String) {
        app = context.applicationContext
        SettingsManager.getInstance(context).holdConversationForTest()
        // The rig renews test mode before every step (desk_loop renew_before_step): a renewal of the same run keeps
        // private-on, or the switch was gone by the next step (row 2026-11-23 15:35, private-question-read).
        if (runId() != runId) privateFlag = false
        state.turnOn(runId, now())
        AppLogger.i(TAG, "Test mode on run=$runId (auto-off in 30 minutes)")
        main.removeCallbacks(expiry)
        main.postDelayed(expiry, TestModeState.AUTO_OFF_MS + 100)
        changed()
    }

    fun off() {
        main.removeCallbacks(expiry)
        if (state.turnOff()) AppLogger.i(TAG, "Test mode off (adb)")
        ended()
    }

    private fun ended() {
        privateFlag = false
        app?.let { if (SettingsManager.getInstance(it).restoreConversationAfterTest()) AppLogger.i(TAG, "The owner's conversation is back") }
        changed()
    }

    /** AppLogger feeds every line here so the readout can show the last Directive result. */
    fun noteLog(tag: String, msg: String) = state.noteLog(tag, msg)

    fun changed() { main.post { screenListener?.invoke() } }
}
