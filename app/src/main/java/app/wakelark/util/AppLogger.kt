package app.wakelark.util

/**
 * AppLogger — global logging singleton for the Wakelark app.
 * Routes logs to LogBuffer and Logcat. [i] also passes every info line to TestMode.noteLog, at any level, for the test-mode readout.
 *
 * Warnings and errors are always kept. [logLevel] only decides the quieter lines:
 *   WARN  = 1  — Settings, Diagnostics, "Errors only": no info or debug lines
 *   INFO  = 2  — "Normal": info lines too (SSE events, API calls)
 *   DEBUG = 3  — "Verbose" (default): debug lines too
 * ERROR (0) and NONE (-1) are old stored values; DiagLevel reads them as WARN.
 */
object AppLogger {
    val buffer = LogBuffer(maxSize = 3000)

    // Log level constants — declare FIRST so they're in scope for logLevel init
    const val NONE = -1
    const val ERROR = 0
    const val WARN = 1
    const val INFO = 2
    const val DEBUG = 3

    // Default: Verbose until the stored setting is read (WakelarkApp). Warnings and errors are always kept.
    @Volatile var logLevel: Int = DEBUG

    fun d(tag: String, msg: String) {
        if (logLevel >= DEBUG) {
            buffer.add(LogBuffer.Level.DEBUG, tag, msg)
            android.util.Log.d(tag, msg)
        }
    }

    fun i(tag: String, msg: String) {
        app.wakelark.testmode.TestMode.noteLog(tag, msg)  // the test mode readout shows the last Directive result
        if (logLevel >= INFO) {
            buffer.add(LogBuffer.Level.INFO, tag, msg)
            android.util.Log.i(tag, msg)
        }
    }

    fun w(tag: String, msg: String) {
        buffer.add(LogBuffer.Level.WARN, tag, msg)
        android.util.Log.w(tag, msg)
    }

    fun e(tag: String, msg: String, tr: Throwable? = null) {
        buffer.add(LogBuffer.Level.ERROR, tag, msg + (tr?.let { "\n${it.stackTraceToString()}" } ?: ""))
        android.util.Log.e(tag, msg, tr)
    }

    fun getLogBuffer(): String {
        return buffer.getFormatted(500)
    }

    fun clearLogBuffer() {
        buffer.clear()
    }
}
