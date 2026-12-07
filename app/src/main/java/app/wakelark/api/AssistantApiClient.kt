package app.wakelark.api

import android.os.SystemClock
import app.wakelark.util.AppLogger
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import okhttp3.*
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

private data class SseRequestTrace(
    val id: String,
    val startElapsedMs: Long
)

/**
 * Sends voice turns to the server and streams the replies back.
 * Each turn is one POST to /v1/responses. The reply arrives as server-sent events (SSE).
 * Uses coroutines (no runBlocking) so the main thread is never blocked.
 * Also holds look() and warm(), the two other server calls.
 *
 * Flow:
 *   1. POST /v1/responses with the transcribed text (JSON body, SSE streaming).
 *   2. Parse SSE events. Each response.output_text.delta event gives a text chunk.
 *      Two delta formats are accepted:
 *      - Plain servers: delta is a String.
 *      - OpenAI Responses API: delta is a JSONObject with content[0].text.
 *
 * API contract (OpenResponses-style `POST /v1/responses`, see docs/ARCHITECTURE.md):
 *   - JSON `user`: a stable per-install id.
 *   - Optional JSON `previous_response_id` to continue a conversation; captured from
 *     `response.created` / `response.completed`. No id means a new conversation.
 *   - Optional `Authorization: Bearer <token>` when the user sets an API token.
 *   streamResponse(...) starts a turn; its chunks, done and errors arrive on `events` (no replay).
 *   events: SharedFlow<ApiEvent>
 *   close() cancels all streams. The client cannot be used after that.
 */
class AssistantApiClient(
    private val retryPolicy: RetryPolicy = RetryPolicy(),
    private var apiTimeoutSeconds: Int = 30,
) {

    sealed class ApiEvent {
        data class Chunk(val text: String) : ApiEvent()
        data class Done(val fullText: String) : ApiEvent()
        /** [kind] picks the spoken line; by default it is read from the message ("HTTP 503: ...", "Stream timed out"). */
        data class Error(
            val message: String,
            val retryable: Boolean = false,
            val kind: ApiErrorKind = ApiErrorKind.classify(message),
        ) : ApiEvent()
    }

    // Do not replay the last terminal event to new collectors. Screens re-subscribe
    // after returning from Settings, and replaying the last Done event re-appends/re-speaks
    // the previous the assistant response.
    private val _events = MutableSharedFlow<ApiEvent>(extraBufferCapacity = 64, replay = 0)
    val events: SharedFlow<ApiEvent> = _events.asSharedFlow()

    private var client = buildClient()
    private val clientGuard = Any()

    // Structured concurrency: one stream job at a time
    private var streamJob: Job? = null
    private val scopeJob = SupervisorJob()
    private val scope = CoroutineScope(Dispatchers.Main.immediate + scopeJob)

    /** Called when a stream completes. The argument is the OpenResponses response id, or null if the server sent none. */
    var onOpenResponsesResponseIdCompleted: ((responseId: String?) -> Unit)? = null

    private fun buildClient() = OkHttpClient.Builder()
        .dispatcher(okhttp3.Dispatcher())
        .connectTimeout(apiTimeoutSeconds.toLong(), TimeUnit.SECONDS)
        .readTimeout(apiTimeoutSeconds.toLong() * 2, TimeUnit.SECONDS)
        .writeTimeout(apiTimeoutSeconds.toLong(), TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    fun setTimeout(seconds: Int) {
        if (apiTimeoutSeconds != seconds) {
            apiTimeoutSeconds = seconds
            client = buildClient()
            AppLogger.d(TAG, "API timeout updated to ${seconds}s")
        }
    }

    private var activeEventSource: EventSource? = null

    /** Build the SSE streaming request with all headers and body. */
    private fun buildSseRequest(
        baseUrl: String,
        token: String,
        text: String,
        openResponsesUser: String,
        previousResponseId: String?,
        appMode: String?,
        images: List<ByteArray> = emptyList(),
        turnId: String = UUID.randomUUID().toString(),
        phoneData: String? = null
    ): Pair<Request, SseRequestTrace> {
        val cleanBaseUrl = baseUrl.trimEnd('/')
        val streamingUrl = "$cleanBaseUrl/v1/responses"

        val trace = SseRequestTrace(
            id = UUID.randomUUID().toString().replace("-", "").take(8),
            startElapsedMs = SystemClock.elapsedRealtime()
        )
        AppLogger.i(
            TAG,
            "SSE trace[${trace.id}] streamResponse → $streamingUrl user=${openResponsesUser.take(24)} prevResp=${previousResponseId?.take(16) ?: "none"}"
        )

        val jsonBody = JSONObject().apply {
            put("model", DEFAULT_MODEL)
            put("input", buildInput(text, images))
            put("stream", true)
            put("user", openResponsesUser)
            if (!previousResponseId.isNullOrBlank()) {
                put("previous_response_id", previousResponseId)
            }
            // The skill profile picked on the Skills screen (api/Profiles), for as long as it is active.
            Profiles.active.value?.let { put("metadata", JSONObject().put("profile", it)) }
            /*
             * Per-turn fields from the app (2026-10-29: the messages a "When I ask" question is
             * about, texts/LocalInbox). Optional context: a failure here loses the field, never the turn.
             */
            try {
                extraBody?.invoke(text, images.isNotEmpty())?.forEach { (k, v) -> put(k, v) }
            } catch (e: Exception) {
                AppLogger.w(TAG, "extra request fields skipped: ${e.javaClass.simpleName}")
            }
        }.toString()

        val request = Request.Builder()
            .url(streamingUrl)
            .addHeader("Accept", "text/event-stream")
            // Build tag on every turn so the server and its logs know which app version is talking.
            .addHeader("x-app-version", app.wakelark.util.BuildInfo.LABEL)
            // The assistant's name for the server prompt (voice-bridge.py assistant_name).
            // Percent-encoded: header values must be ASCII and a name may not be ("Zoë").
            .addHeader("x-assistant-name", java.net.URLEncoder.encode(app.wakelark.settings.AssistantName.current, "UTF-8"))
            .addHeader("Cache-Control", "no-cache")
            // One id per turn, kept on a retry: the bridge replays a finished reply for it, or waits for the running one (TURN_HEADER).
            .addHeader(TURN_HEADER, turnId)
            .addHeader("Content-Type", "application/json")
            .also {
                // The API token is optional: a server on a private network may need none.
                if (token.isNotBlank()) it.addHeader("Authorization", "Bearer $token")
                // The phone's time zone, so the time the server stamps on a turn is the phone's, not the server's.
                app.wakelark.state.TimeZoneHeader.value()?.let { zone -> it.addHeader("x-timezone", zone) }
                if (!appMode.isNullOrBlank()) it.addHeader("x-app-mode", appMode)
                // Contacts or messages the assistant asked for (commands/PhoneData): base64, so ASCII whatever the names are.
                if (!phoneData.isNullOrBlank()) it.addHeader(app.wakelark.commands.PhoneData.HEADER, phoneData)
                // Test mode (desk rig, adb only): label the turn with the run id so reviewers can tell it from a real one.
                app.wakelark.testmode.TestMode.runId()?.let { run -> it.addHeader(app.wakelark.testmode.TestModeHeader.HEADER, run); AppLogger.i(TAG, "turn labelled test run=$run") }
                // The phone's running timers, so the assistant answers from the live list
                // instead of guessing from logs. Labels are the user's own words; ASCII only.
                extraHeaders?.invoke()?.forEach { (k, v) -> it.addHeader(k, v) }
                // Where the request may look (location/LocationResolver): the setting's mode, a position only when allowed for these words.
                try { locationHeaders?.invoke(text)?.forEach { (k, v) -> it.addHeader(k, v) } }
                catch (e: Exception) { AppLogger.w(TAG, "location headers skipped: ${e.javaClass.simpleName}") }
                // 12 or 24 hour time and metric or imperial units, resolved on the phone, so the
                // reply is written the way the user reads it ("time=12h;units=imperial").
                try { prefsHeader?.invoke()?.takeIf { v -> v.isNotBlank() }?.let { v -> it.addHeader(app.wakelark.settings.SpeechPrefs.HEADER, v) } }
                catch (e: Exception) { AppLogger.w(TAG, "x-prefs header skipped: ${e.javaClass.simpleName}") }
                // Whether a note or other write waits for a yes or happens with a cancel window ("confirm" or "undo:5").
                try { writeModeHeader?.invoke()?.takeIf { v -> v.isNotBlank() }?.let { v -> it.addHeader(app.wakelark.settings.WriteMode.HEADER, v) } }
                catch (e: Exception) { AppLogger.w(TAG, "x-write-mode header skipped: ${e.javaClass.simpleName}") }
                // A short hash of the phone's state document; the server asks for the document again when it differs (state/).
                try { stateHashHeader?.invoke()?.takeIf { v -> v.isNotBlank() }?.let { v -> it.addHeader(app.wakelark.state.PhoneStateRequest.HASH_HEADER, v) } }
                catch (e: Exception) { AppLogger.w(TAG, "x-state-hash header skipped: ${e.javaClass.simpleName}") }
            }
            .post(jsonBody.toRequestBody("application/json".toMediaType()))
            .build()

        return Pair(request, trace)
    }

    /**
     * Stop the stream in flight. For a reply whose remaining words are no longer wanted (an
     * action in it already ran); the cancelled stream ends as a CANCELLED error, which the
     * service ignores.
     */
    fun cancelStream() {
        // The reply's id still belongs in the chain: the turn happened, only its tail is unwanted.
        responseIds.takeOnCancel()?.let { onOpenResponsesResponseIdCompleted?.invoke(it) }
        streamJob?.cancel(CancellationException("Stopped by the app"))
        synchronized(clientGuard) {
            activeEventSource?.cancel()
            activeEventSource = null
        }
    }

    /**
     * Stream a voice query to the assistant and receive SSE responses.
     * Cancels any in-flight stream before starting a new one.
     *
     * @param openResponsesUser OpenResponses `user` field — must be stable across turns on this device.
     * @param previousResponseId Optional OpenResponses `previous_response_id` for multi-turn continuity.
     */
    fun streamResponse(
        baseUrl: String,
        token: String,
        text: String,
        openResponsesUser: String,
        previousResponseId: String? = null,
        appMode: String? = null,
        images: List<ByteArray> = emptyList(),
        turnId: String = UUID.randomUUID().toString(),
        phoneData: String? = null
    ) {
        // Cancel previous stream without blocking
        streamJob?.cancel(CancellationException("Superseded by a newer stream"))
        synchronized(clientGuard) {
            activeEventSource?.cancel()
            activeEventSource = null
        }

        val (request, trace) = buildSseRequest(baseUrl, token, text, openResponsesUser, previousResponseId, appMode, images, turnId, phoneData)

        responseIds.reset()
        deltaSeen = false
        streamJob = scope.launch {
            openEventSourceWithRetry(request, trace, baseUrl, token)
        }
    }

    /** The ids of the stream in flight (see [ResponseIdKeeper]) and whether any reply text has arrived (no retry after that). */
    private val responseIds = ResponseIdKeeper()
    @Volatile private var deltaSeen = false

    /**
     * Open an SSE event source with retry for initial connection failures (RetryPolicy:
     * network unreachable, DNS, etc.). There is no mid-stream reconnect.
     */
    private suspend fun openEventSourceWithRetry(
        request: Request,
        trace: SseRequestTrace,
        baseUrl: String,
        token: String
    ) {
        try {
            retryPolicy.executeWithRetry(canRetry = { !deltaSeen }) {
                openEventSource(request, trace)
            }
        } catch (e: CancellationException) {
            throw e  // stopped by the app or superseded: not an error to speak
        } catch (e: Exception) {
            val msg = e.message ?: "Unknown error"
            val retryable = retryPolicy.isRetryable(e)
            AppLogger.e(TAG, "SSE trace[${trace.id}] retries exhausted — $msg (retryable=$retryable)")
            _events.emit(ApiEvent.Error(msg, retryable = retryable, kind = ApiErrorKind.classify(e)))
        }
    }

    private suspend fun openEventSource(
        request: Request,
        trace: SseRequestTrace
    ) {
        withContext(Dispatchers.IO) {
            val listener = EventSourceListenerImpl(trace, request)
            val eventSource = EventSources.createFactory(client).newEventSource(request, listener)
            listener.bind(eventSource)  // so listener.cancel() and the idle timeout close the socket
            synchronized(clientGuard) {
                activeEventSource = eventSource
            }

            val currentJob = currentCoroutineContext().job
            currentJob.invokeOnCompletion { listener.cancel() }

            // A cancel (superseded stream, or the app stopping a reply) propagates from here:
            // swallowing it let a reconnect loop with no suspension point spin and flood the
            // main thread until the heap ran out. There is no
            // mid-stream reconnect; a drop ends the stream and RetryPolicy decides.
            try {
                listener.await()
            } finally {
                synchronized(clientGuard) { activeEventSource = null }
            }
        }
    }

    private inner class EventSourceListenerImpl(
        private val trace: SseRequestTrace,
        private val request: Request,
    ) : EventSourceListener() {

        private val eventBaseUrl: String get() = request.url.toString()
        private val eventToken: String get() = request.header("Authorization")?.removePrefix("Bearer ") ?: ""

        private val textBuilder = StringBuilder()
        private var streamDone = false

        /** OpenResponses response id from `response.created` / `response.completed` (for next `previous_response_id`). */
        private var openResponsesResponseId: String? = null

        @Volatile
        internal var failureReason: Throwable? = null

        internal val terminalEventEmitted = AtomicBoolean(false)

        /** Fresh signal per listener — reset on reconnect so await() works on new instance. */
        private var completionSignal = CompletableDeferred<Unit>()

        @Volatile
        private var lastActivityAtMs = SystemClock.elapsedRealtime()
        @Volatile
        private var lastEventInfo: String = "none"
        @Volatile
        private var eventSource: EventSource? = null

        @Volatile
        private var httpOpenElapsedMs: Long = 0L
        @Volatile
        private var firstSseEventElapsedMs: Long = 0L
        @Volatile
        private var firstDeltaElapsedMs: Long = 0L
        @Volatile
        private var lastDeltaElapsedMs: Long = 0L

        fun bind(eventSource: EventSource) {
            this.eventSource = eventSource
        }

        fun cancel() {
            try { eventSource?.cancel() } catch (_: Exception) { }
        }

        suspend fun await() {
            val idleTimeoutMs = apiTimeoutSeconds * 1000L
            while (!completionSignal.isCompleted) {
                val idleForMs = SystemClock.elapsedRealtime() - lastActivityAtMs
                if (idleForMs >= idleTimeoutMs) {
                    AppLogger.e(
                        TAG,
                        "SSE trace[${trace.id}] await idle-timeout ${apiTimeoutSeconds}s lastEvent=$lastEventInfo — closing"
                    )
                    streamDone = true
                    if (terminalEventEmitted.compareAndSet(false, true)) {
                        AppLogger.e(TAG, "SSE trace[${trace.id}] terminal=idleTimeout lastEvent=$lastEventInfo")
                        // No HTTP response ever opened: the request never got through (a dead
                        // spot, 2026-10-26 16:25 and 10-27 15:46), so that is the connection.
                        _events.tryEmit(ApiEvent.Error("Stream timed out", retryable = true,
                            kind = if (httpOpenElapsedMs == 0L) ApiErrorKind.NETWORK else ApiErrorKind.TIMEOUT))
                    }
                    eventSource?.cancel()
                    break
                }
                // The bridge sends a heartbeat every 5 s once the turn has started. Two missed before any reply
                // text means the connection died, not the turn: 2026-11-12 12:53 the bridge answered in 2 s and
                // the phone waited out 30 s, then said it could not reach the server. Retried with the same turn id.
                if (openResponsesResponseId != null && !deltaSeen && idleForMs >= STALL_MS) {
                    AppLogger.w(TAG, "SSE trace[${trace.id}] no heartbeat for ${idleForMs}ms — reconnecting for the same turn")
                    streamDone = true
                    eventSource?.cancel()
                    throw IOException("Stream stalled")
                }
                delay(minOf(250L, idleTimeoutMs - idleForMs, STALL_MS))
            }
            failureReason?.let { throw it }
        }

        private fun markActivity() {
            lastActivityAtMs = SystemClock.elapsedRealtime()
        }

        override fun onOpen(eventSource: EventSource, response: Response) {
            markActivity()
            httpOpenElapsedMs = SystemClock.elapsedRealtime()
            if (app.wakelark.state.PhoneStateRequest.isStale(response.header(app.wakelark.state.PhoneStateRequest.STALE_HEADER))) {
                try { onPhoneStateStale?.invoke() } catch (e: Exception) { AppLogger.w(TAG, "state resend skipped: ${e.javaClass.simpleName}") }
            }
            AppLogger.i(
                TAG,
                "SSE trace[${trace.id}] connected HTTP ${response.code} openDtMs=${httpOpenElapsedMs - trace.startElapsedMs}"
            )
        }

        override fun onEvent(
            eventSource: EventSource,
            id: String?,
            type: String?,
            data: String
        ) {
            markActivity()
            lastEventInfo = "type=$type data=${data.trim().take(40)}"
            val trimmed = data.trim()
            if (firstSseEventElapsedMs == 0L && !type.isNullOrBlank()) {
                firstSseEventElapsedMs = SystemClock.elapsedRealtime()
                val afterOpen = if (httpOpenElapsedMs > 0L) firstSseEventElapsedMs - httpOpenElapsedMs else -1L
                AppLogger.i(TAG, "SSE trace[${trace.id}] firstSseEvent type=$type afterOpenMs=$afterOpen")
            }
            AppLogger.d(TAG, "SSE raw[type=$type] data=${trimmed.take(80)}")

            // Guard: null type → TYPE_MISMATCH
            if (type == null) {
                AppLogger.e(TAG, "SSE: TYPE_MISMATCH — received type=null (expected: response.output_text.delta | done | close | response.completed)")
                return
            }

            // Guard: empty data
            if (trimmed.isEmpty()) {
                AppLogger.d(TAG, "SSE BRANCH_EXIT: type=$type → empty data, dropped")
                return
            }

            // Guard: stream already done
            if (streamDone) {
                AppLogger.w(TAG, "SSE BRANCH_EXIT: type=$type → stream already done, dropped")
                return
            }

            // Handle raw [DONE] line
            if (trimmed == "[DONE]") {
                emitDone()
                return
            }

            // Handle done / close event types
            if (type == "done" || type == "close") {
                emitDone()
                return
            }

            // Handle response.output_text.delta
            if (type == "response.output_text.delta") {
                handleTextDelta(trimmed)
                return
            }

            // Handle response.created — capture OpenResponses id for previous_response_id chain
            if (type == "response.created") {
                captureOpenResponsesIdFromJson(trimmed)
                AppLogger.i(TAG, "SSE trace[${trace.id}] response.created id=${openResponsesResponseId?.take(24) ?: "none"}")
                return
            }

            // Handle response.completed
            if (type == "response.completed") {
                captureOpenResponsesIdFromJson(trimmed)
                if (Profiles.endedBy(trimmed)) Profiles.clear("ended by the server")
                emitDone()
                return
            }

            if (type == "response.failed") {
                AppLogger.e(TAG, "SSE trace[${trace.id}] response.failed data=${trimmed.take(120)}")
                streamDone = true
                if (terminalEventEmitted.compareAndSet(false, true)) {
                    scope.launch {
                        _events.emit(ApiEvent.Error("Response failed", retryable = false, kind = ApiErrorKind.SERVER))
                    }
                }
                completionSignal.complete(Unit)
                return
            }

            // A short line for the chat only, never spoken (v54: "New conversation" when the server lost the session).
            if (type == "response.wakelark_notice") {
                val line = try { org.json.JSONObject(trimmed).optString("chat").trim().take(80) } catch (e: Exception) { "" }
                if (line.isNotEmpty()) {
                    AppLogger.i(TAG, "SSE trace[${trace.id}] chat notice: $line")
                    try { onChatNotice?.invoke(line) } catch (e: Exception) { AppLogger.w(TAG, "chat notice skipped: ${e.javaClass.simpleName}") }
                }
                return
            }

            // Other response.* streaming events (in_progress, output_item.*, etc.) — ignore but keep stream alive
            if (type.startsWith("response.")) {
                AppLogger.d(TAG, "SSE: ancillary event type=$type")
                return
            }

            // All other event types → TYPE_MISMATCH ERROR
            AppLogger.e(TAG, "SSE: TYPE_MISMATCH — received type=$type, expected=response.output_text.delta | done | close | response.completed")
            AppLogger.d(TAG, "SSE BRANCH_EXIT: type=$type → unhandled, dropped")
        }

        private fun captureOpenResponsesIdFromJson(data: String) {
            try {
                val obj = JSONObject(data)
                val id = obj.optString("id", "").trim()
                if (id.isNotBlank()) {
                    openResponsesResponseId = id
                    responseIds.created(id)
                }
            } catch (_: Exception) {
                // non-JSON or missing id — ignore
            }
        }

        private fun handleTextDelta(data: String) {
            AppLogger.d(TAG, "SSE delta BRANCH_ENTRY: raw=${data.take(60)}")
            try {
                val textChunk = SseDeltaParser.parseOutputTextDeltaJson(data)

                if (textChunk != null) {
                    val now = SystemClock.elapsedRealtime()
                    if (firstDeltaElapsedMs == 0L) {
                        firstDeltaElapsedMs = now
                        val dt = if (httpOpenElapsedMs > 0L) now - httpOpenElapsedMs else -1L
                        AppLogger.i(TAG, "SSE trace[${trace.id}] firstDelta afterOpenMs=$dt chunk='${textChunk.take(40)}'")
                    }
                    lastDeltaElapsedMs = now
                    deltaSeen = true
                    textBuilder.append(textChunk)
                    scope.launch {
                        _events.emit(ApiEvent.Chunk(textChunk))
                    }
                } else {
                    AppLogger.d(TAG, "SSE delta BRANCH_EXIT: skipped (blank/null)")
                }
            } catch (e: Exception) {
                val missingKey = if (e is org.json.JSONException) "delta" else "unknown"
                AppLogger.e(TAG, "SSE trace[${trace.id}] delta JSON error key=$missingKey msg=${e.message} raw=${data.take(80)}")
            }
        }

        private fun emitDone() {
            AppLogger.d(TAG, "SSE emitDone BRANCH_ENTRY: streamDone=$streamDone, textBuilder.length=${textBuilder.length}")
            if (streamDone) {
                AppLogger.d(TAG, "SSE emitDone BRANCH_EXIT: already done, skipped")
                return
            }
            streamDone = true
            val full = textBuilder.toString().trim()
            textBuilder.clear()
            val emitted = terminalEventEmitted.compareAndSet(false, true)
            if (emitted) {
                scope.launch {
                    _events.emit(ApiEvent.Done(full))
                }
            }
            val rid = openResponsesResponseId
            if (rid != null) {
                AppLogger.i(TAG, "SSE trace[${trace.id}] openResponsesId=${rid.take(32)}…")
            }
            responseIds.completed()
            onOpenResponsesResponseIdCompleted?.invoke(rid)
            completionSignal.complete(Unit)
            val now = SystemClock.elapsedRealtime()
            val totalMs = now - trace.startElapsedMs
            val firstD = if (firstDeltaElapsedMs > 0L && httpOpenElapsedMs > 0L) firstDeltaElapsedMs - httpOpenElapsedMs else -1L
            val lastD = if (lastDeltaElapsedMs > 0L && httpOpenElapsedMs > 0L) lastDeltaElapsedMs - httpOpenElapsedMs else -1L
            AppLogger.i(
                TAG,
                "SSE trace[${trace.id}] terminal=done totalMs=$totalMs firstDeltaAfterOpenMs=$firstD lastDeltaAfterOpenMs=$lastD len=${full.length} emitted=$emitted"
            )
        }

        override fun onClosed(eventSource: EventSource) {
            markActivity()
            AppLogger.i(TAG, "SSE: onClosed — streamDone=$streamDone")
            if (!streamDone && textBuilder.isNotEmpty()) {
                AppLogger.i(TAG, "SSE: closed without done event — emitting accumulated text")
                emitDone()
            } else if (!streamDone) {
                streamDone = true
                if (terminalEventEmitted.compareAndSet(false, true)) {
                    scope.launch {
                        _events.emit(ApiEvent.Done(""))
                    }
                }
            }
            completionSignal.complete(Unit)
        }

        override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
            markActivity()
            val httpCode = response?.code ?: 0
            val responseBodyPreview = try {
                response?.peekBody(2048)?.string()?.trim().orEmpty()
            } catch (_: Exception) {
                ""
            }
            val nonRetryable = httpCode in listOf(400, 401, 403, 404)
            if (nonRetryable) {
                val msg = buildString {
                    append("HTTP ")
                    append(httpCode)
                    append(": ")
                    append(response?.message?.ifBlank { "Client error" } ?: "Client error")
                    if (responseBodyPreview.isNotBlank()) {
                        append(" | body=")
                        append(responseBodyPreview.take(400))
                    }
                }
                AppLogger.e(TAG, "SSE trace[${trace.id}] terminal=error nonRetryable $msg")
                streamDone = true
                if (terminalEventEmitted.compareAndSet(false, true)) {
                    scope.launch {
                        _events.emit(ApiEvent.Error(msg, retryable = false, kind = ApiErrorKind.fromHttp(httpCode)))
                    }
                }
                completionSignal.complete(Unit)
                return
            }
            val msg = when {
                t != null -> t.message ?: "Unknown error"
                response != null -> buildString {
                    append("HTTP ")
                    append(response.code)
                    append(": ")
                    append(response.message)
                    if (responseBodyPreview.isNotBlank()) {
                        append(" | body=")
                        append(responseBodyPreview.take(400))
                    }
                }
                else -> "SSE failure"
            }
            AppLogger.w(TAG, "SSE trace[${trace.id}] failure=$msg http=$httpCode — reconnect pending")
            // Keep the status code and the original exception: flattened into message text,
            // a 503 or a read timeout was later spoken as a lost connection.
            failureReason = if (httpCode >= 400) HttpFailure(httpCode, msg) else IOException(msg, t)
            completionSignal.complete(Unit)
        }
    }

    /** What a camera-mode look returned: the answer JSON, or why there is none. */
    sealed class LookResult {
        data class Answer(val json: String) : LookResult()
        data class Failed(val code: Int, val message: String) : LookResult()
    }

    /**
     * One camera-mode frame to the bridge's /v1/look: a
     * plain JSON POST, separate from the voice stream, so the frame never enters the voice
     * session. [onSent] runs once the request body has gone out, which is when the screen's
     * status dot turns from "sent" to "thinking". Own client: the server's look can retry once,
     * so it gets a longer read timeout than a voice turn's first byte.
     */
    suspend fun look(baseUrl: String, token: String, body: JSONObject, onSent: () -> Unit): LookResult = withContext(Dispatchers.IO) {
        // The request is built inside the try: a malformed server address made url() throw
        // IllegalArgumentException outside it, and the look never ended.
        try {
            val url = baseUrl.trimEnd('/') + "/v1/look"
            val json = body.toString().toRequestBody("application/json".toMediaType())
            val tracked = object : RequestBody() {
                override fun contentType() = json.contentType()
                override fun contentLength() = json.contentLength()
                override fun writeTo(sink: okio.BufferedSink) {
                    json.writeTo(sink)
                    sink.flush()
                    onSent()
                }
            }
            val request = Request.Builder()
                .url(url)
                .addHeader("x-app-version", app.wakelark.util.BuildInfo.LABEL)
                .also { if (token.isNotBlank()) it.addHeader("Authorization", "Bearer $token") }
                .post(tracked)
                .build()
            val lookClient = client.newBuilder()
                .readTimeout(LOOK_READ_TIMEOUT_S, TimeUnit.SECONDS)
                .callTimeout(LOOK_READ_TIMEOUT_S + 10, TimeUnit.SECONDS)
                .build()
            lookClient.newCall(request).execute().use { r ->
                val text = r.body?.string().orEmpty()
                if (r.isSuccessful) LookResult.Answer(text)
                else LookResult.Failed(r.code, try { JSONObject(text).optString("error", text) } catch (_: Exception) { text.take(200) })
            }
        } catch (e: IOException) {
            AppLogger.w(TAG, "look failed: ${e.message}")
            LookResult.Failed(0, e.message ?: "network error")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.w(TAG, "look failed: ${e.javaClass.simpleName} ${e.message}")
            LookResult.Failed(-1, e.message ?: e.javaClass.simpleName)
        }
    }

    /**
     * Warm-up call (WarmCall): asks the server to have its assistant process ready and opens the
     * connection the first turn will reuse. Returns the server's state word, or null when it
     * could not be reached. Never throws: a failed warm-up changes nothing for the next turn.
     */
    suspend fun warm(baseUrl: String, token: String, previousResponseId: String?): String? = withContext(Dispatchers.IO) {
        try {
            val warmClient = client.newBuilder().callTimeout(15, TimeUnit.SECONDS).build()
            warmClient.newCall(WarmCall.request(baseUrl, token, previousResponseId)).execute().use { r ->
                if (r.isSuccessful) WarmCall.stateOf(r.body?.string().orEmpty()) else null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.d(TAG, "warm call failed: ${e.javaClass.simpleName}")
            null
        }
    }

    /**
     * Drop the request in flight: the voice button or "cancel" while the assistant is thinking.
     * Cancelling the collector in VoiceService only stops listening to the stream; this closes
     * the connection too, so a late chunk cannot reach the next turn. Unlike [close] the client
     * stays usable.
     */
    fun cancelActive() {
        try {
            streamJob?.cancel(CancellationException("Cancelled by the user"))
            streamJob = null
            synchronized(clientGuard) {
                activeEventSource?.cancel()
                activeEventSource = null
            }
        } catch (e: Exception) {
            AppLogger.e(TAG, "cancelActive error", e)
        }
    }

    fun close() {
        try {
            streamJob?.cancel(CancellationException("AssistantApiClient closed"))
            streamJob = null
            synchronized(clientGuard) {
                activeEventSource?.cancel()
                activeEventSource = null
            }
            client.dispatcher.cancelAll()
            scopeJob.cancel()
        } catch (e: Exception) {
            AppLogger.e(TAG, "close error", e)
        }
    }

    companion object {
        /** The turn's id; the bridge (bridge.py _replay) answers a retry of a turn it already ran from its copy. */
        const val TURN_HEADER = "x-turn-id"
        /** No event this long after `response.created`, with no reply text yet: the stream is dead (bridge KEEPALIVE_S is 5). */
        const val STALL_MS = 12_000L
        /** Extra request headers supplied by the app (set by VoiceService). */
        @Volatile var extraHeaders: (() -> Map<String, String>)? = null
        /** Location headers for the request with these words (location/LocationResolver); kept apart from [extraHeaders] because they depend on the text. */
        @Volatile var locationHeaders: ((String) -> Map<String, String>)? = null
        /** Value of the `x-prefs` header (settings/SpeechPrefs), set by WakelarkApp so typed and spoken turns both carry it. */
        @Volatile var prefsHeader: (() -> String)? = null
        /** Value of the `x-write-mode` header (settings/WriteMode), set by WakelarkApp. */
        @Volatile var writeModeHeader: (() -> String)? = null
        /** Value of the `x-state-hash` header (state/PhoneStateSync), set by WakelarkApp. */
        @Volatile var stateHashHeader: (() -> String?)? = null
        /** The server answered a turn with `x-phone-state: stale`: send the state again (state/PhoneStateSync), set by WakelarkApp. */
        @Volatile var onPhoneStateStale: (() -> Unit)? = null
        /** The server sent a chat-only line (`response.wakelark_notice`): add it to the transcript, unspoken. Set by WakelarkApp. */
        @Volatile var onChatNotice: ((String) -> Unit)? = null
        /**
         * Extra JSON body fields for one turn, from its text and whether photos go with it (set by
         * WakelarkApp, so typed and spoken turns both get them). Kept generic: the client does
         * not know what the fields mean.
         */
        @Volatile var extraBody: ((text: String, hasImages: Boolean) -> Map<String, Any>?)? = null

        /**
         * OpenResponses `input`: a plain string for speech, or the array form with an
         * input_image data URL per attached photo (voice-bridge.py parse_input).
         */
        internal fun buildInput(text: String, images: List<ByteArray>): Any {
            if (images.isEmpty()) return text
            val content = JSONArray()
            if (text.isNotBlank()) content.put(JSONObject().put("type", "input_text").put("text", text))
            for (jpeg in images) {
                val b64 = java.util.Base64.getEncoder().encodeToString(jpeg)
                content.put(JSONObject().put("type", "input_image").put("image_url", "data:image/jpeg;base64,$b64"))
            }
            return JSONArray().put(JSONObject().put("role", "user").put("content", content))
        }

        private const val TAG = "AssistantApiClient"
        /** The bridge allows 25 s per look attempt and retries once on a broken answer. */
        private const val LOOK_READ_TIMEOUT_S = 60L
        /** Sent as the request `model`; servers that route by model can map it, others ignore it. */
        const val DEFAULT_MODEL = "default"
    }
}
