package app.wakelark.screenshot

import android.os.Handler
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import app.wakelark.R
import app.wakelark.settings.SettingsManager
import app.wakelark.util.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** "Take a screenshot" by voice; the voice service lends it the turn's speech, its result line and the send to the assistant. */
class ScreenshotRunner(private val service: LifecycleService, private val handler: Handler, private val host: Host) {
    interface Host {
        val settings: SettingsManager
        fun takeTurnLocally()
        fun userLine(text: String)
        fun sayLocal(line: String)
        fun speakLocal(text: String)
        fun appendAssistantMessage(text: String)
        fun finishDirective(line: String, ok: Boolean)
        fun playStateCue(key: String, fallbackSound: String?)
        fun sendToAssistantAndSpeak(text: String)
    }

    /**
     * "Take a screenshot" / "look at my screen": capture first (before any cue or speech can
     * change the screen), save a copy to Pictures/Wakelark, then send it with what was said.
     * Not allowed yet: one spoken line, no capture, nothing sent.
     */
    fun runScreenshotCommand(text: String, cmd: ScreenshotCommand) {
        AppLogger.i(TAG, "Screenshot command")
        host.takeTurnLocally()
        if (!ScreenshotService.isConnected()) {
            val say = ScreenAccess.notAllowedLine(service.getString(R.string.app_name), screenAccessTold)
            screenAccessTold = true
            host.userLine(text)
            host.sayLocal(say)
            return
        }
        // Never a screenshot that is not sent: check the server address first, capture second.
        ScreenAccess.sendBlocker(host.settings.getServerUrl())?.let { say ->
            host.userLine(text)
            host.sayLocal(say)
            return
        }
        fun failed(why: String, say: String = ScreenAccess.FAILED) {
            AppLogger.w(TAG, "Screenshot failed: $why")
            app.wakelark.util.PendingAttachments.clear()
            host.userLine(text)
            host.sayLocal(say)
        }
        // Only a shot taken right after this command woke the screen can be a dark frame; a black screen the user
        // is looking at (a dark wallpaper, a video) is real and is sent.
        var woke = false
        // One answer only: the capture or the 5 s watchdog, whichever comes first.
        val once = app.wakelark.camera.OnceCallback<ScreenshotService.Result> { r ->
            when (r) {
                is ScreenshotService.Result.Shot -> if (woke && ScreenWake.isBlack(r.bitmap)) {
                    r.bitmap.recycle()
                    failed("all black", ScreenWakePlan.BLACK_LINE)
                } else {
                    host.playStateCue("thinking", host.settings.getSttAcceptedSound())
                    service.lifecycleScope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            app.wakelark.util.PendingAttachments.addBitmap(r.bitmap, r.uri).also { r.bitmap.recycle() }
                        }
                        if (!ok) failed("could not attach")
                        else {
                            // The picture is attached and going out: that is this command's result, so it is not left to the 30 s watchdog.
                            host.finishDirective("Sent the screenshot to the assistant.", ok = true)
                            host.sendToAssistantAndSpeak(cmd.message())
                            // The send did not start (it returned before taking the picture): drop it, so it
                            // never rides on a later, unrelated message.
                            if (app.wakelark.util.PendingAttachments.count.value > 0) app.wakelark.util.PendingAttachments.clear()
                        }
                    }
                }
                is ScreenshotService.Result.Failed -> failed(r.reason)
                null -> failed("timed out")
            }
        }
        // The screen may be off or locked: wake it and wait for the first frame, or say plainly that it is locked.
        fun capture() {
            handler.postDelayed({ once.complete(null) }, ScreenAccess.CAPTURE_TIMEOUT_MS)
            ScreenshotService.capture(service, host.settings.isCameraSaveCopy()) { r ->
                if (!once.complete(r) && r is ScreenshotService.Result.Shot) r.bitmap.recycle()
            }
        }
        when (val plan = ScreenWake.plan(service)) {
            is ScreenWakePlan.Plan.CaptureNow -> capture()
            is ScreenWakePlan.Plan.WakeThenCapture -> {
                AppLogger.i(TAG, "Screenshot: screen is off, waking it and waiting ${plan.waitMs}ms for the first frame")
                woke = true
                ScreenWake.wake(service, handler)
                handler.postDelayed({ capture() }, plan.waitMs)
            }
            is ScreenWakePlan.Plan.Locked -> {
                AppLogger.i(TAG, "Screenshot: the phone is locked — saying so, no capture")
                if (plan.wake) ScreenWake.wake(service, handler)
                app.wakelark.util.PendingAttachments.clear()
                host.userLine(text)
                host.appendAssistantMessage(plan.line)
                host.finishDirective(plan.line, ok = false)
                host.speakLocal(plan.line)
            }
        }
    }
    private var screenAccessTold = false

    private companion object { const val TAG = "VoiceService" }
}
