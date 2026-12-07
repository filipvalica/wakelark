package app.wakelark.testmode

/**
 * Test mode in memory only (nothing is stored, so a restarted app is never in test mode). It ends by itself
 * [autoOffMs] after it was turned on. Pure, with the clock passed in, so the timing is a JVM test.
 */
class TestModeState(private val autoOffMs: Long = AUTO_OFF_MS) {
    private var run: String? = null
    private var startedAt = 0L

    /** The latest `Directive` result line the app logged (kept whether or not test mode is on). */
    @get:Synchronized var lastResult: String = ""
        private set

    @Synchronized fun turnOn(runId: String, now: Long) { run = runId; startedAt = now }

    /** True when it was on. */
    @Synchronized fun turnOff(): Boolean { val was = run != null; run = null; return was }

    /** The run id while test mode is on; null once it is off or [autoOffMs] has passed. */
    @Synchronized fun run(now: Long): String? { expireIfDue(now); return run }

    /** Ends test mode when its time is up; true when this call ended it. */
    @Synchronized fun expireIfDue(now: Long): Boolean {
        if (run != null && now - startedAt >= autoOffMs) { run = null; return true }
        return false
    }

    /** Milliseconds left, 0 when off. */
    @Synchronized fun remainingMs(now: Long): Long = if (run == null) 0L else (autoOffMs - (now - startedAt)).coerceIn(0L, autoOffMs)

    /** Records a log line when it is a Directive result line. */
    @Synchronized fun noteLog(tag: String, msg: String) {
        if (tag == "Directive" && msg.startsWith("result kind=")) lastResult = msg
    }

    companion object {
        const val AUTO_OFF_MS = 30 * 60 * 1000L
    }
}
