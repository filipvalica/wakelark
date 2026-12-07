package app.wakelark.camera

import app.wakelark.service.Conversation
import android.graphics.Bitmap
import android.os.Handler
import android.os.SystemClock
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import app.wakelark.R
import app.wakelark.service.ServiceForeground
import app.wakelark.settings.SettingsManager
import app.wakelark.setup.JustInTime
import app.wakelark.setup.PermissionAsk
import app.wakelark.util.AppLogger
import kotlinx.coroutines.*

/**
 * Photos by voice: "take a photo" (one-shot camera, the camera screen, or its preview frame), "take a look at this"
 * (the photo or a short burst sent with the sentence) and the shutter signal. The voice service lends it the turn's
 * speech, the send, and the look helpers through [Host].
 */
class PhotoRunner(
    private val service: LifecycleService,
    private val handler: Handler,
    private val permissions: PermissionAsk,
    private val foreground: ServiceForeground,
    private val conv: Conversation,
    private val host: Host,
) {
    interface Host {
        val settings: SettingsManager
        fun takeTurnLocally()
        fun stopSttQuietly()
        fun userLine(text: String)
        fun sayLocal(line: String, shown: String = line)
        fun speakLocal(text: String)
        fun appendUserMessage(text: String, images: List<String>)
        fun appendAssistantMessage(text: String)
        fun finishDirective(line: String, ok: Boolean)
        fun playStateCue(key: String, fallbackSound: String?)
        fun sendToAssistantAndSpeak(text: String)
        fun runTargetLook(text: String)
        suspend fun burstCueIn()
        suspend fun burstCueOut()
        fun jpeg(b: Bitmap): ByteArray
    }

    /** "Take a photo" in camera mode: saved full size to the gallery through the camera screen. */
    fun cameraSavePhoto(text: String) {
        conv.turnInFlight = true
        host.stopSttQuietly()
        val source = CameraMode.frames ?: run { host.speakLocal("The camera is not open."); return }
        // Answered once, by the camera or by the timeout: a shot that never answered (the
        // screen closed between the post and the capture) left turnInFlight set and the mic
        // shut. The camera screen now answers null when it closes;
        // the timeout is the backstop for a camera stack that drops the request.
        lateinit var timeout: Runnable
        val once = OnceCallback<android.net.Uri> { uri ->
            handler.removeCallbacks(timeout)
            if (uri == null) AppLogger.w(TAG, "Camera mode photo: no picture came back")
            photoSaved(text, uri)
        }
        timeout = Runnable { if (once.complete(null)) AppLogger.w(TAG, "Camera mode photo: timed out after ${CAMERA_PHOTO_TIMEOUT_MS}ms") }
        handler.postDelayed(timeout, CAMERA_PHOTO_TIMEOUT_MS)
        source.savePhoto { uri ->
            handler.post {
                // The user was told "I couldn't take the photo" but the picture is in the gallery:
                // show it in the chat too, with no speech (the conversation has moved on).
                if (!once.complete(uri) && uri != null) lateCameraPhoto(text, uri)
            }
        }
    }

    private fun lateCameraPhoto(text: String, uri: android.net.Uri) {
        AppLogger.i(TAG, "Camera mode photo: arrived after the timeout, added to the chat")
        host.appendUserMessage(text, listOf(uri.toString()))
        host.appendAssistantMessage("That photo did save, a little late.")
    }

    /** The picture-taken signal, as set in Phone commands: a click, a short buzz, both or neither. */
    fun shutter() {
        if (host.settings.isShutterSound()) {
            try { android.media.MediaActionSound().play(android.media.MediaActionSound.SHUTTER_CLICK) } catch (_: Exception) { }
        }
        if (host.settings.isShutterVibrate()) {
            try {
                (service.getSystemService(android.content.Context.VIBRATOR_SERVICE) as? android.os.Vibrator)?.vibrate(android.os.VibrationEffect.createOneShot(80, android.os.VibrationEffect.DEFAULT_AMPLITUDE))
            } catch (_: Exception) { }
        }
    }

    private fun photoSaved(text: String, uri: android.net.Uri?) {
        if (uri != null) {
            shutter()
            host.appendUserMessage(text, listOf(uri.toString()))
            host.sayLocal("Took the picture.")
        } else {
            host.userLine(text)
            host.sayLocal("I couldn't take the photo.")
        }
    }

    /**
     * "Take a photo" saves a still to the gallery and says so; "take a look at this, ..."
     * shoots and sends the sentence to the assistant with the photo attached. The shutter
     * click plays from the phone itself, so anyone nearby can hear a photo was taken.
     */
    fun runPhotoCommand(text: String, cmd: PhotoCommand, singleOnly: Boolean = false) {
        AppLogger.i(TAG, "Photo command: ${if (cmd is PhotoCommand.Look) "look" else "take"}")
        host.takeTurnLocally()
        if (!VoicePhoto.hasPermission(service)) {
            host.userLine(text)
            val say = permissions.askPermissionNow(JustInTime.Feature.CAMERA)
            host.sayLocal(say)
            return
        }
        foreground.addGrantedTypes()
        if (cmd is PhotoCommand.Look && cmd.target && host.settings.getServerUrl().isNotBlank()) { host.runTargetLook(text); return }
        // "Take a look at this" with no camera screen: a short burst, attached to the same assistant turn the single photo goes to.
        val burstPlan = if (singleOnly) null else PhotoBurst.plan(cmd, text)
        if (burstPlan != null) { runBurstPhoto(text, cmd, burstPlan); return }
        VoicePhoto.take(service, service, toGallery = GalleryCopy.toGallery(cmd is PhotoCommand.Look, host.settings.isCameraSaveCopy())) { r ->
            when {
                r is VoicePhoto.Result.Saved -> {
                    shutter()
                    if (cmd is PhotoCommand.Look) {
                        host.playStateCue("thinking", host.settings.getSttAcceptedSound())
                        service.lifecycleScope.launch {
                            val ok = withContext(Dispatchers.IO) { app.wakelark.util.PendingAttachments.add(service, r.uri) }
                            if (!ok) AppLogger.w(TAG, "Photo taken but could not be attached")
                            VoicePhoto.discardTemp(r.uri)
                            host.finishDirective("Sent the photo to the assistant.", ok = ok)
                            host.sendToAssistantAndSpeak(text)
                        }
                    } else {
                        host.appendUserMessage(text, listOf(r.uri.toString()))
                        host.sayLocal("Took the picture.")
                    }
                }
                cmd !is PhotoCommand.Look && foreground.hasCamera && CameraMode.frames != null && photoFromPreview(text) -> Unit
                else -> {
                    val say = if (!foreground.hasCamera) "I couldn't use the camera. Try again when you stop." else "I couldn't take the photo."
                    val shown = if (!foreground.hasCamera) "The camera only works after the app has been opened once since the phone restarted. Open ${service.getString(R.string.app_name)}, then try again." else say
                    host.userLine(text)
                    host.sayLocal(say, shown)
                }
            }
        }
    }

    /**
     * "Take a picture" when the service's own camera could not open because the camera screen holds it: the screen's newest
     * preview frame is saved instead, so the command still ends in a picture and a result line. False when the
     * screen has no frame; the caller then says it could not.
     */
    private fun photoFromPreview(text: String): Boolean {
        val frame = CameraMode.frames?.frame(SystemClock.elapsedRealtime()) ?: return false
        AppLogger.i(TAG, "Photo: the camera was busy, saving the open camera screen's frame")
        service.lifecycleScope.launch {
            photoSaved(text, withContext(Dispatchers.IO) { LookGallery.save(service, host.jpeg(frame), "photo") })
        }
        return true
    }

    /**
     * Screenless burst look: the service-bound camera watches for up to the plan's window while the user pans
     * (BurstPicker), and the 1 to 4 kept frames ride on the one assistant turn as attachments, each also
     * saved to Pictures/Wakelark like a voice photo. No more than one kept frame is the single photo as
     * before (a full-size still from the same camera); no camera at all falls back to [runPhotoCommand].
     */
    private fun runBurstPhoto(text: String, cmd: PhotoCommand, plan: LookBurst.Plan) {
        OneShotLook.open(service, service) { cam ->
            if (cam == null) { runPhotoCommand(text, cmd, singleOnly = true); return@open }
            service.lifecycleScope.launch {
                var failed = false
                var sent = 0
                try {
                    if (plan.cue) host.burstCueIn()
                    val got = withTimeoutOrNull(plan.config.windowMs + 3_000L) {
                        suspendCancellableCoroutine<List<Bitmap>> { c -> cam.burst(plan.config) { if (c.isActive) c.resume(it) {} } }
                    }.orEmpty()
                    if (plan.cue) host.burstCueOut()
                    val frames = PhotoBurst.sameSizeAsFirst(got, { it.width }, { it.height })
                    AppLogger.i(TAG, "Photo burst: ${frames.size} frame(s) kept")
                    shutter()
                    if (frames.size > 1) {
                        sent = withContext(Dispatchers.IO) {
                            var n = 0
                            for (f in frames.take(PhotoBurst.room(app.wakelark.util.PendingAttachments.pending))) {
                                val uri = if (GalleryCopy.toGallery(true, host.settings.isCameraSaveCopy())) LookGallery.save(service, host.jpeg(f), "photo") else null
                                if (app.wakelark.util.PendingAttachments.addBitmap(f, uri, app.wakelark.util.PendingAttachments.MAX_BURST)) n++
                            }
                            n
                        }
                    } else {
                        val uri = suspendCancellableCoroutine<android.net.Uri?> { c -> cam.savePhoto(service, GalleryCopy.toGallery(true, host.settings.isCameraSaveCopy())) { if (c.isActive) c.resume(it) {} } }
                        if (uri == null) failed = true
                        else if (withContext(Dispatchers.IO) { app.wakelark.util.PendingAttachments.add(service, uri) }) sent = 1
                        VoicePhoto.discardTemp(uri)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    AppLogger.e(TAG, "Photo burst crashed: ${e.javaClass.simpleName}", e)
                    failed = true
                } finally {
                    cam.close()
                }
                if (failed) { runPhotoCommand(text, cmd, singleOnly = true); return@launch }
                if (!plan.cue) host.playStateCue("thinking", host.settings.getSttAcceptedSound())
                host.finishDirective(if (sent == 1) "Sent the photo to the assistant." else "Sent $sent photos to the assistant.", ok = sent > 0)
                host.sendToAssistantAndSpeak(text)
            }
        }
    }

    private companion object {
        const val TAG = "VoiceService"
        /**
         * Camera mode "take a photo": saving full size takes 1-3 s, up to about 10 on a cold or
         * slow phone; no answer by now means none is coming. A photo that still arrives later is
         * added to the chat (lateCameraPhoto), so the timeout is only about when to stop waiting.
         */
        const val CAMERA_PHOTO_TIMEOUT_MS = 15_000L
    }
}
