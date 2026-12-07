package app.wakelark

import android.app.Application
import android.util.Log
import androidx.appcompat.app.AppCompatDelegate
import app.wakelark.settings.SettingsManager
import app.wakelark.util.AppLogger

/**
 * Application: runs once per process, before any screen or service.
 * onCreate restores timers, the stopwatch and test mode, installs the crash handler, connects the
 * assistant API hooks, applies the saved settings, starts the phone state sync and sets the log level.
 * Each of these steps catches its own errors, so one failure does not stop the later ones. Logging the
 * permissions and any crash from the previous run happens on a background thread.
 * [instance] gives code without a Context access to the application.
 */
class WakelarkApp : Application() {

    override fun onCreate() {
        super.onCreate()
        instance = this
        app.wakelark.ui.AccentTheme.install(this)
        app.wakelark.timers.TimerManager.createChannels(this)
        app.wakelark.timers.TimerManager.rescheduleAll(this)
        app.wakelark.timers.StopwatchManager.restore(this)
        // Alarms are Wakelark's own since v58: forget the old queue for the Clock app without adding anything to it.
        app.wakelark.alarms.ClockSync.migrate(this)
        // Test mode lives in memory: if it ended with the process, put the owner's conversation back (v0.74).
        if (app.wakelark.settings.SettingsManager.getInstance(this).restoreConversationAfterTest())
            app.wakelark.util.AppLogger.i("WakelarkApp", "Test mode had ended with the app: the owner's conversation is back")

        // Installed after timer/alarm restore; crashes in those calls are not captured here.
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            val crashMsg = "UNCAUGHT on ${thread.name}: ${throwable.message}"
            AppLogger.e("WakelarkApp", crashMsg, throwable)
            // Write crash to file for export
            try {
                val crashFile = java.io.File(cacheDir, "last_crash_${System.currentTimeMillis()}.txt")
                crashFile.writeText("$crashMsg\n${Log.getStackTraceString(throwable)}")
            } catch (e: Exception) {
                Log.e("WakelarkApp", "Failed to write crash file", e)
            }
            // 2026-10-30 11:21: an OutOfMemoryError at the 256 MB heap limit, cause unknown. One
            // heap dump (overwritten each time) finds the leak where reading code did not.
            if (generateSequence(throwable) { it.cause }.any { it is OutOfMemoryError }) {
                try {
                    val dir = getExternalFilesDir(null) ?: cacheDir
                    android.os.Debug.dumpHprofData(java.io.File(dir, "oom.hprof").absolutePath)
                    AppLogger.e("WakelarkApp", "heap dump written to ${dir.absolutePath}/oom.hprof")
                } catch (e: Throwable) {
                    Log.e("WakelarkApp", "Failed to write heap dump", e)
                }
            }
            defaultHandler?.uncaughtException(thread, throwable)
        }

        val settings = try { SettingsManager.getInstance(this) } catch (e: Exception) {
            AppLogger.e("WakelarkApp", "Failed to init settings", e)
            return
        }
        // Each step in its own try: one failing must not leave later turns without their headers.
        try {
            // Settings "When I ask": the messages a question is about go with that turn only.
            app.wakelark.api.AssistantApiClient.extraBody = { text, hasImages ->
                app.wakelark.texts.LocalInbox.attachment(this, text, hasImages)
                    ?.let { mapOf(app.wakelark.texts.LocalInbox.FIELD to it) }
            }
            app.wakelark.api.AssistantApiClient.prefsHeader = { settings.prefsHeader() }
            app.wakelark.api.AssistantApiClient.writeModeHeader = { settings.writeModeHeader() }
            // The phone's state lives in a file on the user's server; each turn carries only its hash (state/PhoneStateSync).
            app.wakelark.api.AssistantApiClient.stateHashHeader = { app.wakelark.state.PhoneStateSync.hashHeader() }
            app.wakelark.api.AssistantApiClient.onPhoneStateStale = { app.wakelark.state.PhoneStateSync.onStale() }
            app.wakelark.api.AssistantApiClient.onChatNotice = { line -> app.wakelark.ui.ChatHistoryManager(this).appendAssistantMessage(line) }
        } catch (e: Exception) {
            AppLogger.e("WakelarkApp", "Failed to install the assistant hooks", e)
        }
        try {
            AppCompatDelegate.setDefaultNightMode(settings.nightMode())
            // Diagnostics upload and wake clips follow their own settings; the log level is set below.
            app.wakelark.diag.DiagUploader.enabled = settings.isDiagUpload()
            app.wakelark.diag.WakeClips.enabled = settings.isWakeClips()
            app.wakelark.diag.WakeClips.baseUrl = settings.getServerUrl()
            app.wakelark.diag.WakeClips.token = settings.getApiToken()
            app.wakelark.diag.DiagUploader.token = settings.getApiToken()
            app.wakelark.settings.AssistantName.current = settings.getAssistantName()
        } catch (e: Exception) {
            AppLogger.e("WakelarkApp", "Failed to apply settings", e)
        }
        try {
            app.wakelark.state.PhoneStateSync.start(this, settings)
        } catch (e: Exception) {
            AppLogger.e("WakelarkApp", "Failed to start the phone state sync", e)
        }
        try {
            // The Diagnostics setting decides; diagnostics upload no longer forces Verbose.
            AppLogger.logLevel = settings.getLogLevel()
            AppLogger.i("WakelarkApp", "Application started build=${app.wakelark.util.BuildInfo.LABEL} (logLevel=${AppLogger.logLevel})")
        } catch (e: Exception) {
            AppLogger.e("WakelarkApp", "Failed to set the log level", e)
        }
        // Only log lines, many binder calls: off the main thread so a start from an alarm or notification is not held up.
        Thread({
            logPermissions()
            // Surface any crash from the previous run into the log so it ships with the next upload.
            try {
                cacheDir.listFiles { f -> f.name.startsWith("last_crash_") }?.forEach { f ->
                    AppLogger.e("WakelarkApp", "PREVIOUS CRASH (${f.name}): ${f.readText().take(3000)}")
                    f.delete()
                }
            } catch (e: Exception) {
                AppLogger.w("WakelarkApp", "could not replay the previous crash: ${e.message}")
            }
        }, "perm-log").start()
    }

    /**
     * Every runtime permission the app asks for, granted or not, plus the special accesses, so
     * the phone log answers "is it allowed?" without a trip to Settings. Until v36 the only
     * record was the result of tapping the Settings permission button.
     */
    private fun logPermissions() {
        try {
            val info = packageManager.getPackageInfo(packageName, android.content.pm.PackageManager.GET_PERMISSIONS)
            val names = info.requestedPermissions.orEmpty()
            val flags = info.requestedPermissionsFlags ?: IntArray(names.size)
            val dangerous = names.indices.filter {
                try {
                    val p = packageManager.getPermissionInfo(names[it], 0)
                    // protection is API 28; below it the older field (v68 audit: NoSuchMethodError is not caught by the Exception catch).
                    @Suppress("DEPRECATION") val base = if (android.os.Build.VERSION.SDK_INT >= 28) p.protection else p.protectionLevel
                    (base and android.content.pm.PermissionInfo.PROTECTION_MASK_BASE) == android.content.pm.PermissionInfo.PROTECTION_DANGEROUS
                } catch (_: Exception) { false }
            }
            val list = dangerous.joinToString(", ") {
                val ok = (flags[it] and android.content.pm.PackageInfo.REQUESTED_PERMISSION_GRANTED) != 0
                "${names[it].substringAfterLast('.')}=${if (ok) "yes" else "NO"}"
            }
            val listener = app.wakelark.texts.MessageListener.hasAccess(this)
            val battery = (getSystemService(POWER_SERVICE) as android.os.PowerManager).isIgnoringBatteryOptimizations(packageName)
            AppLogger.i("WakelarkApp", "permissions: $list; notifications access=${if (listener) "yes" else "NO"}, battery unrestricted=${if (battery) "yes" else "NO"}")
            AppLogger.i("WakelarkApp", "voice button routes: ${app.wakelark.button.VoiceButton.describeRoutes(this)}")
        } catch (e: Exception) {
            AppLogger.w("WakelarkApp", "could not list permissions: ${e.message}")
        }
    }

    companion object {
        lateinit var instance: WakelarkApp
            private set
    }
}
