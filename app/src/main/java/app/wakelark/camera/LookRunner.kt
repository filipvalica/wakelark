package app.wakelark.camera

import app.wakelark.service.Conversation
import android.content.Intent
import android.graphics.Bitmap
import android.os.Handler
import android.os.SystemClock
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import app.wakelark.R
import app.wakelark.api.AssistantApiClient
import app.wakelark.diag.DiagUploader
import app.wakelark.audio.CuePlayer
import app.wakelark.navigation.ActivityStarter
import app.wakelark.settings.SettingsManager
import app.wakelark.setup.PermissionAsk
import app.wakelark.ui.ChatHistoryManager
import app.wakelark.ui.lookContextOf
import app.wakelark.util.AppLogger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

/**
 * Camera mode by voice and the looks: open and close the camera screen, "look" (a question about the frame, queued
 * one at a time, with zoom rounds and close looks), the one-shot target look with no camera screen, and the burst cues.
 * The voice service lends it the turn's speech, the listening state the look ends on, and the send through [Host].
 */
class LookRunner(
    private val service: LifecycleService,
    private val handler: Handler,
    private val permissions: PermissionAsk,
    private val cuePlayer: CuePlayer,
    private val photos: PhotoRunner,
    private val watchMode: WatchRunner,
    private val conv: Conversation,
    private val host: Host,
) {
    private val chatHistoryManager get() = host.chat

    interface Host {
        val settings: SettingsManager
        val assistantApi: AssistantApiClient
        /** Read on use: the chat is set up in onCreate, after the first reset may build this runner. */
        val chat: ChatHistoryManager
        fun takeTurnLocally()
        fun stopSttQuietly()
        fun onVoiceButton(source: String)
        fun flushUtterance()
        fun returnToWakeWordListening()
        fun userLine(text: String)
        fun sayLocal(line: String, shown: String = line)
        fun speakLocal(text: String)
        fun playStateCue(key: String, fallbackSound: String?): Long
        fun sendToAssistantAndSpeak(text: String)
    }

    /** One frame's worth of asking: what was said, and when speech ended (elapsedRealtime). */
    class LookTrigger(val text: String, val endMs: Long)

    /** End of the last words heard; the sharpest frame from the second before it is sent. */
    var lastSpeechEndMs = 0L
    val lookQueue = LookQueue<LookTrigger>()
    /** A close look asked for by the last answer: the region, on a frame of this size. */
    var nextCrop: Pair<Box, LookFrames.Size>? = null
    /** The frame the last camera look was answered about, for "this one or the one before" (LookCompare). Dropped when camera mode closes. */
    var lastAnswered: Bitmap? = null
    /** The JPEG that went out for [lastAnswered], so a compare does not encode it again. */
    var lastAnsweredJpeg: ByteArray? = null

    /** [more]: the rest of a burst look's pictures with their JPEGs; [frame] is the first. */
    private class LookFramesOut(val frame: Bitmap, val jpeg: ByteArray, val cropJpeg: ByteArray?, val cropOnFrame: Box?, val more: List<Pair<Bitmap, ByteArray>> = emptyList())

    /**
     * "Stop camera" also works while the camera screen is stopped (phone locked), when camera
     * mode otherwise counts as off: the screen is still there and must be closed. The other
     * camera words need the camera on screen.
     */
    fun cameraModeCommand(text: String): CameraModeCommand? =
        CameraModeCommand.parse(text, CameraMode.isActive)
            ?: CameraModeCommand.parse(text, CameraMode.isOpen).takeIf { it == CameraModeCommand.LEAVE }

    fun runCameraModeCommand(text: String, cmd: CameraModeCommand) {
        AppLogger.i(TAG, "Camera mode command: $cmd")
        when (cmd) {
            CameraModeCommand.ENTER -> openCameraMode(text)
            CameraModeCommand.LEAVE -> {
                CameraMode.requestClose()
                lookQueue.clear()
                nextCrop = null
                lastAnswered = null
                lastAnsweredJpeg = null
                host.userLine(text)
                host.sayLocal("Camera off.")
            }
            CameraModeCommand.LIVE -> {
                CameraMode.goLive()
                host.speakLocal("Live.")
            }
            CameraModeCommand.LOOK -> cameraLook(text)
            CameraModeCommand.ZOOM_IN, CameraModeCommand.ZOOM_IN_MORE, CameraModeCommand.ZOOM_MAX, CameraModeCommand.ZOOM_RESET -> cameraZoom(text, cmd)
            CameraModeCommand.WATCH, CameraModeCommand.WATCH_QUIET -> watchMode.startWatching(text, quiet = cmd == CameraModeCommand.WATCH_QUIET || host.settings.isWatchQuiet())
            CameraModeCommand.UNWATCH -> {
                CameraMode.setWatching(false)
                host.userLine(text)
                host.sayLocal("Not watching any more.")
            }
        }
    }

    /**
     * "Camera mode", or [[do: camera mode]] from the assistant (so it can look when asked whether it can
     * see something, instead of asking for a photo). Android lets a background service open
     * a screen only while the app is on screen, so if the camera has not come up in a few
     * seconds the phone says what to do instead of going quiet.
     */
    fun openCameraMode(text: String, watch: Boolean = false) {
        // Android silently refuses a screen started from the background (another app in front,
        // e.g. Maps on the dash), so "camera mode" times out while a
        // "take a look" works, as the one-shot photo needs no screen. Take that look instead.
        val canOpen = ActivityStarter.canOpenNow(service)
        AppLogger.i(TAG, "Camera mode: ${if (CameraMode.isActive) "already on" else if (canOpen) "opening the screen" else "app not on screen"}")
        if (!CameraMode.isActive && !canOpen && !watch && VoicePhoto.hasPermission(service)) {
            AppLogger.i(TAG, "Camera mode: screen cannot open from the background, taking one look instead")
            photos.runPhotoCommand("take a look at this, what do you see", PhotoCommand.Look("what do you see"))
            return
        }
        host.userLine(text)
        if (!VoicePhoto.hasPermission(service)) {
            val say = permissions.askPermissionNow(app.wakelark.setup.JustInTime.Feature.CAMERA)
            host.sayLocal(say)
            return
        }
        host.takeTurnLocally()
        val wasOn = CameraMode.isActive
        try {
            service.startActivity(Intent(service, CameraActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        } catch (e: Exception) {
            AppLogger.w(TAG, "Camera mode: could not open the screen: ${e.message}")
        }
        service.lifecycleScope.launch {
            val opened = wasOn || withTimeoutOrNull(3_000L) { CameraMode.active.first { it } } != null
            val say = when {
                watch && (wasOn || opened) -> WatchRemarks.confirmation(host.settings.getWatchRemarks(), CameraMode.watchQuiet)
                wasOn -> "Camera mode is on. Ask me about what you see."
                opened -> "Camera on. Ask me about what you see."
                watch -> "Watching needs the app on screen. Open it and say watch me again."
                else -> "I couldn't open the camera screen."
            }
            AppLogger.i(TAG, "Camera mode: screen ${if (opened) "open" else "did not open"}")
            chatHistoryManager.appendAssistantMessage(if (opened) say else "Camera mode needs the app on screen. Open ${service.getString(R.string.app_name)} and say camera mode again.")
            host.speakLocal(say)
        }
    }

    /** The screen's Look button: a frame now while listening; otherwise it opens the mic like the voice button. */
    fun onCameraLookTapped() {
        when {
            lookQueue.busy -> cameraLook("")
            !conv.isVoiceActive -> host.onVoiceButton("camera-look")
            conv.turnInFlight -> AppLogger.i(TAG, "Camera Look tapped while the assistant talks: ignored")
            else -> {
                conv.pendingUtterance.setLength(0)
                conv.pendingUtterance.append("look")
                host.flushUtterance()
            }
        }
    }

    /** End of an utterance in camera mode, a look word, or the Look button. */
    fun cameraLook(text: String) {
        val end = if (lastSpeechEndMs > 0L) lastSpeechEndMs else SystemClock.elapsedRealtime()
        val t = LookTrigger(text, end)
        val start = lookQueue.submit(t, if (text.isBlank()) "tap" else "speech", SystemClock.elapsedRealtime())
        if (start == null) {
            AppLogger.i(TAG, "Look: one frame already in flight, this one waits (or was a repeat)")
            if (!conv.turnInFlight) host.returnToWakeWordListening()
            return
        }
        runLook(start)
    }

    // ===== Look =====

    private fun runLook(t: LookTrigger) {
        watchMode.cancel()  // a question always goes first; a glance in flight is dropped
        host.takeTurnLocally()
        val baseUrl = host.settings.getServerUrl()
        val token = host.settings.getApiToken()
        val source = CameraMode.frames
        if (baseUrl.isBlank() || source == null) {
            lookFailed(t, if (baseUrl.isBlank()) "The server address is not set." else "The camera is not open.")
            return
        }
        val crop = nextCrop
        nextCrop = null
        // "Look along the shelf": a short spoken cue to start panning, then the normal thinking cue once the frames are sent.
        val plan = if (crop == null && !LookCompare.asks(t.text)) LookBurst.plan(t.text) else null
        // A pan is cued in captureLookFrames, right before the window opens (BurstCues); every other look says "thinking" now.
        if (plan?.cue != true) host.playStateCue("thinking", host.settings.getSttAcceptedSound())
        CameraMode.setStatus(CameraMode.Status.SENT)
        CameraMode.lastActivityMs = SystemClock.elapsedRealtime()
        conv.lookJob = service.lifecycleScope.launch {
            // Anything thrown here (a bitmap that cannot be made, out of memory) used to leave
            // conv.turnInFlight set and the queue busy, and the app ignored every sentence after it
            // until restarted. A failed look is spoken and the app listens again.
            try {
                lookOnce(t, baseUrl, token, source, crop, plan)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                AppLogger.e(TAG, "Look crashed: ${e.javaClass.simpleName}", e)
                lookFailed(t, "Something went wrong with the picture. Say look to try again.")
            }
        }
    }

    private suspend fun lookOnce(t: LookTrigger, baseUrl: String, token: String, source: CameraMode.FrameSource, crop: Pair<Box, LookFrames.Size>?, plan: LookBurst.Plan?) {
        val out = captureLookFrames(source, t.endMs, crop, plan)
        if (out == null) {
            lookFailed(t, "The camera isn't ready yet. Try again in a moment.")
            return
        }
        val w = out.frame.width
        val h = out.frame.height
        val body = lookBody(out.jpeg, w, h, t.text, zoomed = false)
        if (out.cropJpeg != null && out.cropOnFrame != null) {
            val b = out.cropOnFrame
            body.put("crop", org.json.JSONObject()
                .put("image", java.util.Base64.getEncoder().encodeToString(out.cropJpeg))
                .put("box", org.json.JSONArray(listOf(b.x1, b.y1, b.x2, b.y2).map { it.toDouble() })))
        }
        if (out.more.isNotEmpty()) {
            val all = listOf(out.jpeg) + out.more.map { it.second }
            body.put("images", org.json.JSONArray(all.map { java.util.Base64.getEncoder().encodeToString(it) }))
        }
        // "This one or the one before": the last answered frame goes first, the live one second.
        val earlier = if (out.more.isEmpty() && out.cropJpeg == null) LookCompare.earlier(t.text, lastAnswered) { it.width == w && it.height == h && !it.isRecycled } else null
        val earlierJpeg = if (earlier == null) null else lastAnsweredJpeg ?: withContext(Dispatchers.Default) { jpeg(earlier) }
        if (earlier != null && earlierJpeg != null) {
            body.put("images", org.json.JSONArray(listOf(earlierJpeg, out.jpeg).map { java.util.Base64.getEncoder().encodeToString(it) }))
            body.put("compare", true)
            CameraMode.session?.compared()
        }
        CameraMode.framesSent++
        CameraMode.lastFrameSentMs = SystemClock.elapsedRealtime()
        AppLogger.i(TAG, "Look: ${w}x$h ${out.jpeg.size / 1024} KB${if (out.cropJpeg != null) " + close-up ${out.cropJpeg.size / 1024} KB" else ""}${if (out.more.isNotEmpty()) " + ${out.more.size} more (burst)" else ""}${if (earlier != null) " + earlier frame (compare)" else ""}, frame ${CameraMode.framesSent}")
        val t0 = SystemClock.elapsedRealtime()
        val r = host.assistantApi.look(baseUrl, token, body) { CameraMode.setStatus(CameraMode.Status.THINKING) }
        AppLogger.i(TAG, "Look: answer in ${SystemClock.elapsedRealtime() - t0} ms")
        when (r) {
            is AssistantApiClient.LookResult.Answer -> {
                noteLookCost(r.json)
                val a = LookAnswer.parse(r.json, w, h, frames = if (earlier != null) 2 else 1 + out.more.size)
                if (a == null) lookFailed(t, "I couldn't make sense of the picture. Say look to try again.")
                else if (a.request == LookAnswer.ZOOM_TO) zoomRound(t, baseUrl, token, source, a)
                else onLookAnswer(t, out.frame, out.jpeg, a, if (earlier != null) listOf(earlier, out.frame) else if (out.more.isEmpty()) emptyList() else listOf(out.frame) + out.more.map { it.first }, if (earlier != null) listOf(earlierJpeg ?: out.jpeg, out.jpeg) else if (out.more.isEmpty()) emptyList() else listOf(out.jpeg) + out.more.map { it.second }, compared = earlier != null)
            }
            is AssistantApiClient.LookResult.Failed -> {
                AppLogger.w(TAG, "Look failed: ${r.code} ${r.message}")
                lookFailed(t, when (r.code) {
                    504 -> "That took too long. Say look to try again."
                    0 -> "I lost the connection to the server."
                    else -> "I couldn't get an answer about the picture."
                })
            }
        }
        DiagUploader.upload(baseUrl, "look-done")
    }

    /**
     * The frame or frames for one look. A close look (the last answer asked for "closer" or a
     * crop) takes a full-resolution still and sends the whole view at 768 x 576 plus the region
     * at 512 x 384; otherwise the sharpest preview frame at 1024 x 768 (LookFrames).
     */
    private suspend fun captureLookFrames(source: CameraMode.FrameSource, endMs: Long, crop: Pair<Box, LookFrames.Size>?, plan: LookBurst.Plan? = null): LookFramesOut? {
        // Focus and metering at the centre (or the tapped point) settle first, 600 ms at most, and the frame is newer than that.
        // Not before a pan: a focus lock at the centre would blur the frames that follow.
        if (plan?.mode != LookBurst.Mode.PAN) {
            withTimeoutOrNull(1_500L) { suspendCancellableCoroutine<Unit> { cont -> source.settle { if (cont.isActive) cont.resume(Unit) {} } } }
        }
        if (crop != null) {
            val still = withTimeoutOrNull(6_000L) {
                suspendCancellableCoroutine<Bitmap?> { cont -> source.still { b -> if (cont.isActive) cont.resume(b) {} } }
            }
            if (still != null) {
                return withContext(Dispatchers.Default) {
                    val size = LookFrames.closeFull(still.width, still.height)
                    val frame = Bitmap.createScaledBitmap(still, size.w, size.h, true)
                    val plan = LookFrames.cropPlan(crop.first, crop.second.w, crop.second.h, still.width, still.height, size)
                    val s = plan.source
                    val region = Bitmap.createBitmap(still, s.x1.toInt(), s.y1.toInt(),
                        s.width.toInt().coerceIn(1, still.width - s.x1.toInt()), s.height.toInt().coerceIn(1, still.height - s.y1.toInt()))
                    val close = Bitmap.createScaledBitmap(region, plan.size.w, plan.size.h, true)
                    LookFramesOut(frame, jpeg(frame), jpeg(close), plan.onFrame)
                }
            }
            AppLogger.w(TAG, "Look: no still for the close look, sending a preview frame")
        }
        // A retried question (the first try came back with no words) keeps the frame from the first try (RetryFrame).
        val held = if (plan?.mode == LookBurst.Mode.PAN) null else retryFrame.take(SystemClock.elapsedRealtime())
        if (held != null) {
            AppLogger.i(TAG, "Look: retried question, using the frame held from the first try")
            return withContext(Dispatchers.Default) { LookFramesOut(held, jpeg(held), null, null) }
        }
        if (plan != null) {
            if (plan.cue) burstCueIn()
            val burst = withTimeoutOrNull(plan.config.windowMs + 2_000L) {
                suspendCancellableCoroutine<List<Bitmap>?> { cont -> source.burst(plan.config) { b -> if (cont.isActive) cont.resume(b) {} } }
            }.orEmpty()
            // One size per call: a phone turned mid-pan leaves the first orientation's frames.
            val same = burst.filter { it.width == burst.first().width && it.height == burst.first().height }
            AppLogger.i(TAG, "Look: burst window over, ${same.size} frame(s) kept")
            if (plan.cue) burstCueOut()
            if (same.size > 1) {
                return withContext(Dispatchers.Default) {
                    LookFramesOut(same[0], jpeg(same[0]), null, null, same.drop(1).map { it to jpeg(it) })
                }
            }
            same.firstOrNull()?.let { f -> return withContext(Dispatchers.Default) { LookFramesOut(f, jpeg(f), null, null) } }
            AppLogger.w(TAG, "Look: the burst gave no frames, taking the newest preview frame")
        }
        val frame = source.frame(endMs) ?: return null
        return withContext(Dispatchers.Default) { LookFramesOut(frame, jpeg(frame), null, null) }
    }

    /** The frame held from a question that came back with no words, for the retry (camera mode). */
    val retryFrame = RetryFrame<Bitmap>()

    /**
     * Before a burst's window: the lead ("Pan slowly" when Cue style is Spoken), then the start tone, and only
     * then does the caller open the window, so the user has time to move the phone (BurstCues).
     */
    suspend fun burstCueIn() {
        val st = BurstCues.steps(host.settings.getCueMode())
        val leadMs = if (st.lead == BurstCues.Lead.SPOKEN_PAN) host.playStateCue(LookBurst.CUE_KEY, null) else 0L
        delay(BurstCues.windowOpensAfterMs(leadMs))
        if (st.startTone) cuePlayer.play(app.wakelark.R.raw.ack_chirp_01, 1.0f, "tone(burst-start)")
        AppLogger.i(TAG, "Burst: window opens (cue ${host.settings.getCueMode().stored})")
    }

    /** After a burst's window: the done tone, then a beat so the "thinking" cue that follows does not talk over it. */
    suspend fun burstCueOut() {
        if (!BurstCues.steps(host.settings.getCueMode()).doneTone) return
        val ms = cuePlayer.play(app.wakelark.R.raw.done_tone, 1.0f, "tone(burst-done)")
        delay(ms + 100L)
        host.playStateCue("thinking", host.settings.getSttAcceptedSound())
    }

    fun jpeg(b: Bitmap): ByteArray = java.io.ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()

    /**
     * The last six chat lines as text: the look call never sees the voice session.
     * Message and call lines (fromTexts) are left out: they hold message bodies, reply drafts and
     * contact names, which never leave the phone unless message sharing is on (otherwise a
     * look right after "read my texts" would send the message to the model).
     */
    fun lookContext(): String = lookContextOf(chatHistoryManager.observe().value)

    /** [frameJpeg] and [framesJpeg] are the already-encoded bytes of [frame] and [frames], same order. */
    private fun onLookAnswer(t: LookTrigger, frame: Bitmap, frameJpeg: ByteArray, a: LookAnswer, frames: List<Bitmap> = emptyList(), framesJpeg: List<ByteArray> = emptyList(), compared: Boolean = false) {
        CameraMode.setStatus(CameraMode.Status.IDLE)
        // An answer that lands after "stop camera" would be spoken after "Camera off." and its
        // close-up request would crop the next session's first frame.
        if (!CameraMode.isActive) {
            lookQueue.clear()
            AppLogger.i(TAG, "Look: answer after camera mode closed, dropped")
            // The look had set conv.turnInFlight: without ending the turn the app stayed deaf to the wake phrase.
            if (conv.turnInFlight || conv.isVoiceActive) host.returnToWakeWordListening()
            return
        }
        if (a.handOff) {
            // Not about the view ("what's on my calendar"): the assistant answers as usual.
            AppLogger.i(TAG, "Look: not about the camera, handing to the assistant")
            lookQueue.clear()
            host.sendToAssistantAndSpeak(t.text)
            return
        }
        val shownFrame = frames.getOrNull(a.frameToShow - 1) ?: frame
        // After a comparison the live frame is the one a next "the one before" means; otherwise the frame the answer opens on.
        val shownJpeg = framesJpeg.getOrNull(a.frameToShow - 1) ?: frameJpeg
        lastAnswered = if (compared) frame else shownFrame
        lastAnsweredJpeg = if (compared) frameJpeg else shownJpeg
        CameraMode.show(CameraMode.Shown(shownFrame, a, frames))
        keepStill(shownJpeg)
        nextCrop = a.nextCrop?.let { it to LookFrames.Size(a.frameW, a.frameH) }
        AppLogger.i(TAG, "Look: ${a.boxes.size} boxes, request=${a.request}, say=${a.say.take(60)}")
        chatHistoryManager.appendUserMessage(lookLabel(t))
        // The detail sits under the answer in the chat; only "say" is spoken.
        chatHistoryManager.appendAssistantMessage(a.chatText)
        // The queue is idle from here; a barge-in that drops conv.afterSpeaking just loses the waiting look.
        lookQueue.done()?.let { next -> conv.afterSpeaking = { lookQueue.resubmit(next)?.let { runLook(it) } } }
        host.speakLocal(a.spokenText)
    }

    // ── automatic zoom (lane Z): the model names the target, the phone zooms to it and reads it from a full-resolution still ──

    /** A still that produced an answer goes to the app's own folder, not the gallery (LookGallery.saveStill), unless copies are switched off in Settings. */
    fun keepStill(bytes: ByteArray) {
        if (!host.settings.isCameraSaveCopy()) return
        service.lifecycleScope.launch(Dispatchers.IO) { if (LookGallery.saveStill(service, bytes) != null) CameraMode.session?.keptStill() }
    }

    /** The look call's cost (the bridge reports cost_usd) added to the session counters; returns it. */
    fun noteLookCost(json: String): Double =
        (try { org.json.JSONObject(json).optDouble("cost_usd", 0.0) } catch (_: Exception) { 0.0 }).also { CameraMode.session?.cost(it) }

    /** "Zoom in" and its kin in camera mode: act first, then one short report with the ratio. */
    private fun cameraZoom(text: String, cmd: CameraModeCommand) {
        val source = CameraMode.frames ?: run { host.speakLocal("The camera is not open."); return }
        conv.turnInFlight = true
        host.stopSttQuietly()
        // One answer: the camera's, or the watchdog's when the camera screen closed under the request.
        val once = app.wakelark.camera.OnceCallback<CameraMode.ZoomChange> { change ->
            val say = ZoomSteps.reply(cmd, change)
            AppLogger.i(TAG, "Camera zoom $cmd: ${change?.before} -> ${change?.after}")
            host.userLine(text)
            host.sayLocal(say)
        }
        handler.postDelayed({ once.complete(null) }, ZoomSteps.WATCHDOG_MS)
        source.zoom(cmd) { change -> handler.post { once.complete(change) } }
    }

    private fun lookBody(jpeg: ByteArray, w: Int, h: Int, question: String, zoomed: Boolean): org.json.JSONObject =
        org.json.JSONObject()
            .put("session_id", host.settings.getPreviousResponseIdOrNull() ?: org.json.JSONObject.NULL)
            .put("image", java.util.Base64.getEncoder().encodeToString(jpeg))
            .put("width", w).put("height", h)
            .put("mode", "find")
            .put("question", question)
            .put("context", lookContext())
            .also { if (zoomed) it.put("zoomed", true) }

    /**
     * Camera mode, the answer asked to zoom_to a target: zoom the camera toward its box, focus,
     * take one full-resolution still, cut it to the box and ask once more (the second answer
     * never asks for another zoom). One extra round at most, no loop.
     */
    private suspend fun zoomRound(t: LookTrigger, baseUrl: String, token: String, source: CameraMode.FrameSource, a: LookAnswer) {
        val box = a.zoomBox
        val info = source.zoomInfo()
        if (box == null || info == null) { lookFailed(t, "I couldn't zoom in on that. Move closer and say look."); return }
        val plan = ZoomPlan.plan(box, a.frameW, a.frameH, info.current, info.min, info.max)
        AppLogger.i(TAG, "Zoom round: ${"%.1f".format(info.current)}x -> ${"%.1f".format(plan.ratio)}x, crop ${plan.crop}")
        zoomShots(t, baseUrl, token, source, plan, 1)
    }

    /** One zoomed picture of a camera-mode zoom round; a blurred answer takes another (ZoomRetry). */
    private suspend fun zoomShots(t: LookTrigger, baseUrl: String, token: String, source: CameraMode.FrameSource, plan: ZoomPlan.Plan, shot: Int) {
        val raw = withTimeoutOrNull(9_000L) { suspendCancellableCoroutine<RawStill?> { cont -> source.zoomShoot(plan.ratio) { if (cont.isActive) cont.resume(it) {} } } }
        val crop = raw?.let { r -> withContext(Dispatchers.Default) { ZoomShooter.decodeCrop(r, plan.crop) } }
        if (crop == null) { lookFailed(t, "I couldn't get a closer picture. Move closer and say look."); return }
        val bytes = withContext(Dispatchers.Default) { jpeg(crop) }
        CameraMode.framesSent++
        CameraMode.lastFrameSentMs = SystemClock.elapsedRealtime()
        AppLogger.i(TAG, "Look (zoomed): ${crop.width}x${crop.height} ${bytes.size / 1024} KB")
        when (val r = host.assistantApi.look(baseUrl, token, lookBody(bytes, crop.width, crop.height, t.text, zoomed = true)) { CameraMode.setStatus(CameraMode.Status.THINKING) }) {
            is AssistantApiClient.LookResult.Answer -> {
                noteLookCost(r.json)
                val a2 = LookAnswer.parse(r.json, crop.width, crop.height, zoomed = true)
                when {
                    a2 == null -> lookFailed(t, "I couldn't make sense of the picture. Say look to try again.")
                    ZoomRetry.retake(a2.blurred, shot) -> {
                        AppLogger.i(TAG, "Zoom round: picture $shot blurred, taking another")
                        zoomShots(t, baseUrl, token, source, plan, shot + 1)
                    }
                    a2.blurred -> lookFailed(t, ZoomRetry.STILL_BLURRED)
                    else -> onLookAnswer(t, crop, bytes, a2)
                }
            }
            is AssistantApiClient.LookResult.Failed -> {
                AppLogger.w(TAG, "Zoomed look failed: ${r.code} ${r.message}")
                lookFailed(t, "I couldn't get an answer about the picture.")
            }
        }
    }

    /**
     * "Take a picture of that license plate", "what does that sign say" with no camera screen
     * (Maps in front on a dash mount): the service-bound camera takes a wide still, the look
     * call finds the target, the camera zooms and takes a second full-resolution still, and the
     * crop is sent for the answer and saved to the gallery. Nothing is spoken before the answer.
     */
    fun runTargetLook(text: String) {
        targetDetail = ""
        val baseUrl = host.settings.getServerUrl()
        val token = host.settings.getApiToken()
        OneShotLook.open(service, service) { cam ->
            if (cam == null) {
                val say = "I couldn't use the camera."
                host.userLine(text); host.sayLocal(say)
                return@open
            }
            service.lifecycleScope.launch {
                var say: String? = null
                var uri: android.net.Uri? = null
                try {
                    val r = withTimeoutOrNull(ZoomRetry.ONE_SHOT_CAP_MS) { targetLook(text, cam, baseUrl, token) }
                    say = r?.first ?: "That took too long."
                    uri = r?.second
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    AppLogger.e(TAG, "Target look crashed: ${e.javaClass.simpleName}", e)
                    say = "Something went wrong with the picture."
                } finally {
                    cam.close()
                }
                if (say == HANDED_OFF) return@launch
                chatHistoryManager.appendUserMessage(text, listOfNotNull(uri?.toString()))
                // The detail of a read-a-sign answer sits under it in the chat; only the short answer is spoken.
                chatHistoryManager.appendAssistantMessage(if (targetDetail.isBlank() || say == null) say ?: "" else "$say\n\n$targetDetail")
                host.speakLocal(say ?: "")
            }
        }
    }

    /** The longer words of the last one-shot look's answer, for the chat only. */
    private var targetDetail = ""

    /** The line to say and the saved picture, or [HANDED_OFF] when the main assistant takes over. */
    private suspend fun targetLook(text: String, cam: OneShotLook, baseUrl: String, token: String): Pair<String, android.net.Uri?> {
        suspend fun still(ratio: Float?) = withTimeoutOrNull(9_000L) { suspendCancellableCoroutine<RawStill?> { cont -> cam.shoot(ratio) { if (cont.isActive) cont.resume(it) {} } } }
        val startedMs = SystemClock.elapsedRealtime()
        val raw1 = still(null) ?: return "I couldn't take the photo." to null
        photos.shutter()
        host.playStateCue("thinking", host.settings.getSttAcceptedSound())
        val wide = withContext(Dispatchers.Default) { ZoomShooter.decodeUpright(raw1, 1024) } ?: return "I couldn't use that picture." to null
        val wideBytes = withContext(Dispatchers.Default) { jpeg(wide) }
        val copies = host.settings.isCameraSaveCopy()
        suspend fun saveWide(): android.net.Uri? = if (!copies) null else withContext(Dispatchers.IO) {
            ZoomShooter.decodeUpright(raw1, 2400)?.let { b -> LookGallery.save(service, java.io.ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray(), "photo") }
        }
        suspend fun ask(bytes: ByteArray, w: Int, h: Int, zoomed: Boolean): LookAnswer? =
            when (val r = host.assistantApi.look(baseUrl, token, lookBody(bytes, w, h, text, zoomed)) {}) {
                is AssistantApiClient.LookResult.Answer -> LookAnswer.parse(r.json, w, h, zoomed = zoomed)
                is AssistantApiClient.LookResult.Failed -> { AppLogger.w(TAG, "Target look failed: ${r.code} ${r.message}"); null }
            }
        val a1 = ask(wideBytes, wide.width, wide.height, false)
        // One line on every one-shot look, zoomed or not, so a log shows that it ran and how the wide picture was answered.
        AppLogger.i(TAG, "Target look: ${text.length} chars asked, wide ${wide.width}x${wide.height}, ${when {
            a1 == null -> "no answer"
            a1.handOff -> "handed to the assistant"
            a1.request == LookAnswer.ZOOM_TO -> "zoom asked"
            else -> "answered"
        }}")
        if (a1 == null) return "I took the picture but couldn't get an answer about it." to saveWide()
        if (a1.handOff) {
            val saved = saveWide()
            withContext(Dispatchers.IO) {
                if (saved != null) app.wakelark.util.PendingAttachments.add(service, saved)
                else ZoomShooter.decodeUpright(raw1, 2400)?.let { b -> app.wakelark.util.PendingAttachments.addBitmap(b); b.recycle() }
            }
            host.sendToAssistantAndSpeak(text)
            return HANDED_OFF to null
        }
        val box = a1.zoomBox
        val info = cam.zoomInfo()
        if (a1.request != LookAnswer.ZOOM_TO || box == null || info == null) {
            if (a1.request != LookAnswer.ZOOM_TO) targetDetail = a1.detail
            return (if (a1.request == LookAnswer.ZOOM_TO) "I couldn't get close enough to read that." else a1.say) to saveWide()
        }
        val plan = ZoomPlan.plan(box, wide.width, wide.height, info.current, info.min, info.max)
        AppLogger.i(TAG, "Target look: zoom ${"%.1f".format(info.current)}x -> ${"%.1f".format(plan.ratio)}x, crop ${plan.crop}")
        // Up to ZoomRetry.MAX_SHOTS zoomed pictures: a blurred one (moving car, phone or subject) is
        // retaken without being asked again.
        var shots = 0
        var saved: android.net.Uri? = null
        while (true) {
            val raw2 = still(plan.ratio)
            shots++
            val crop = raw2?.let { r -> withContext(Dispatchers.Default) { ZoomShooter.decodeCrop(r, plan.crop) } }
            if (crop == null) return "I couldn't get a closer picture." to (saved ?: saveWide())
            val bytes = withContext(Dispatchers.Default) { jpeg(crop) }
            // The gallery save and the look call are independent: run them together.
            val a2 = coroutineScope {
                val savedJob = async(Dispatchers.IO) { LookGallery.saveIfEnabled(copies, service, bytes, "zoom") }
                ask(bytes, crop.width, crop.height, true).also { saved = savedJob.await() }
            }
            if (a2 != null && ZoomRetry.retake(a2.blurred, shots, SystemClock.elapsedRealtime() - startedMs)) {
                AppLogger.i(TAG, "Target look: zoomed picture $shots blurred, taking another")
                continue
            }
            val say = when {
                a2 == null -> "I took the picture but couldn't get an answer about it."
                a2.blurred -> ZoomRetry.STILL_BLURRED
                else -> a2.say.also { targetDetail = a2.detail }
            }
            return say to saved
        }
    }

    private fun lookFailed(t: LookTrigger, say: String) {
        CameraMode.setStatus(CameraMode.Status.IDLE)
        lookQueue.clear()
        chatHistoryManager.appendUserMessage(lookLabel(t))
        host.sayLocal(say)
    }

    private fun lookLabel(t: LookTrigger) = if (t.text.isBlank()) "[camera]" else "${t.text} [camera]"

    private companion object {
        const val TAG = "VoiceService"
        /** targetLook's marker: the main assistant is answering, nothing more to say here. */
        const val HANDED_OFF = "\u0000handed-off"
    }
}
