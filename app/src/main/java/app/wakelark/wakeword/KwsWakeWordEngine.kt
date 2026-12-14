package app.wakelark.wakeword

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import app.wakelark.audio.AudioCleanup
import app.wakelark.audio.AudioRouteProbe
import app.wakelark.audio.ConnectedDevices
import app.wakelark.audio.LiveStatus
import app.wakelark.audio.WakeOpenRoute
import app.wakelark.audio.MicGuard
import app.wakelark.audio.MicGuardState
import app.wakelark.audio.Mic
import app.wakelark.audio.MicDecision
import app.wakelark.audio.MicWhy
import app.wakelark.audio.WakeFilterPolicy
import app.wakelark.audio.WakeMicChoice
import app.wakelark.service.TalkOverConfirm
import app.wakelark.settings.AssistantName
import app.wakelark.util.AppLogger
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * On-device wake phrase spotting: a small keyword-spotting model (sherpa-onnx, zipformer
 * trained on GigaSpeech, Apache-2.0) reading the microphone directly through AudioRecord.
 *
 * Why not SpeechRecognizer ([SpeechRecognizerWakeEngine]): Google's recognizer takes transient
 * audio focus every time it starts listening, and as a wake loop it restarts every few
 * seconds, so an audiobook or music player paused and resumed every ~6 s while the app
 * was armed (focus loss 22 ms after each re-arm). AudioRecord takes no
 * audio focus, so other audio plays on. It also hears soft speech better, and it never
 * stops listening between sessions.
 *
 * The model spots token strings: "hey isaac" from assets/kws/keywords.txt (sixteen spellings
 * tuned on real clips, plus "HEY AS IT": what the model hears when the phrase is said
 * casually; of 77 real tries the phone missed, a replay hears 27 without it and 43 with it,
 * no new false wake in 41 min of real clips, none fired in 2.3 h of podcast speech, but it fires
 * on "...ay as it..." sentences, 45 of 288 look-alikes, and [SelfWakeGuard] does not cover a
 * reply that says one; temp/kws/real_all_bench.py, asit_bench.py, talk_bench.py), and "hey <name>" for a name the user picked, spelled at run time by
 * [WakeKeywords] and added per stream like the lap keywords. [supports] says whether a phrase
 * can use this engine; anything else uses the Google one.
 *
 * Tuning, from a bench of 166 synthetic "hey isaac" clips and 116 look-alike sentences:
 * the detection threshold changed nothing between 0.05 and 0.40, because
 * misses happen when the phrase's tokens drop out of the decoder's search, not when they
 * score low. What helps is spelling the phrase several ways in keywords.txt (one
 * spelling 99/166, sixteen 117/166, no false triggers either way) and a wider search
 * ([maxPaths]: 8 paths 117/166 with 0 false, 10 paths 132/166 with 1 false). So the
 * Settings sensitivity slider sets the search width.
 */
class KwsWakeWordEngine(
    private val context: Context,
    private var sensitivity: Float = 0.5f,
    phrase: String = "Hey Isaac",
    /** The assistant's name; only "hey <this>" gets generated spellings. Settings passes a name typed but not saved yet. */
    name: String = AssistantName.current,
) : WakeWordEngine {

    companion object {
        private const val TAG = "KwsWakeWord"
        private const val SAMPLE_RATE = 16_000
        private const val CHUNK = 1_600  // 100 ms
        private const val DIR = "kws"
        /** Reads at which the route is read again after opening the recorder (about 1 s and 2.5 s). */
        private const val REREAD_AT_1 = 10L
        private const val REREAD_AT_2 = 25L

        /** Start offsets of the decoding streams, in samples (zeros fed first), see [newStreams]. */
        internal val STREAM_OFFSETS = intArrayOf(0, 1_707, 3_413)

        /** The phrase keywords.txt spots, under the tag [FILE_TAG]. */
        private const val FILE_PHRASE = "hey isaac"
        private const val FILE_TAG = "hey_isaac"

        /**
         * What the listener has learned per listening setup ([WakeGainBook]): the gain an arm ends with is the
         * next arm's start, and a guided calibration sets one. Shared by every engine instance; the service loads
         * and saves the calibrations through Settings.
         */
        val gains = WakeGainBook()

        /**
         * Every audio device that has connected and what was chosen for it ([DeviceBook]): mic override, mic gain,
         * road-noise filter, calibration. Shared like [gains]; the service and the Devices page load and save it
         * through Settings.
         */
        val devices = DeviceBook()

        @Volatile private var spotter: KeywordSpotter? = null
        private var spotterPaths = 0
        @Volatile private var spellings: WakeKeywords? = null

        fun supports(context: Context, phrase: String, name: String = AssistantName.current) =
            norm(phrase) == FILE_PHRASE || keywordsFor(context, phrase, name) != null

        /**
         * Stream keywords for "hey <[name]>" when that is the phrase and not the file's, or null
         * otherwise or when the name has letters the model has no tokens for. Only the
         * assistant's own name is spelled: a custom phrase ("Hey Jarvis") was on Google speech
         * recognition before and stays there, rather than moving silently to spellings never
         * benched for it.
         */
        fun keywordsFor(context: Context, phrase: String, name: String = AssistantName.current): String? {
            if (!spellsPhrase(phrase, name)) return null
            val p = norm(phrase)
            // Settings asks on every keystroke in the name field: the last answer is kept.
            last?.let { (q, kw) -> if (q == p) return kw }
            return spellings(context).forName(p.removePrefix("hey ")).also { last = p to it }
        }
        @Volatile private var last: Pair<String, String?>? = null

        /**
         * Whether [keywordsFor] spells [phrase] at all: "hey <[name]>" for a name other than the
         * default. False for "hey isaac" (keywords.txt, unchanged) and for any other phrase.
         */
        fun spellsPhrase(phrase: String, name: String): Boolean {
            val p = norm(phrase)
            return p != FILE_PHRASE && p.startsWith("hey ") && p == norm(AssistantName.wakePhrase(name))
        }

        private fun spellings(context: Context): WakeKeywords = spellings ?: synchronized(this) {
            spellings ?: WakeKeywords.parse(context.assets.open("$DIR/bpe.vocab").bufferedReader().readLines()).also { spellings = it }
        }

        /**
         * "next lap" / "mark lap" / "lap time", spotted with no wake phrase while a stopwatch
         * runs. A bare "lap" is too short for this model: in the bench (12 TTS
         * voices) it caught 9 of 40 and fired on 28 of 120 look-alike sentences ("laptop",
         * "clap", "map"). The two-word forms caught 8/10 clean and 7/10 in car noise, with no
         * false triggers on 319 other clips.
         */
        const val LAP_KEYWORDS = "▁NEXT ▁LA P @lap/▁MAR K ▁LA P @lap/▁LA P ▁TIME @lap"

        /**
         * "stop", spotted only while [onBurst] judges a talk-over burst. Bench (temp/kws/stop_bench3.py,
         * 14 piper voices, peak -10 dBFS): 55 of 72 stop phrases ("stop", "stop it", "please stop", "okay stop",
         * "stop stop"), bare "stop" 9 of 12 clean and 5 of 12 in car noise with the gain clipping; 10 of 120 look-alikes
         * ("top", "step", "the stock market") and 7 of 175 general clips fire, which is why it is never armed on its own,
         * only behind the talk-over level trigger. "cancel" was dropped: 7 of 12, with "council" firing 7 of 12.
         * A looser threshold or a boost did not help.
         */
        const val STOP_KEYWORDS = "▁ST O P @${TalkOverConfirm.STOP_TAG}"

        /**
         * Settings slider 0..1 to the decoder's search width: 8 to 16, 12 at the default 0.5.
         * Bench (83 positives, 236 negatives incl. look-alikes, temp/kws/boost_bench.py):
         * 8 paths caught 61/57/49 (clean / car 0 dB / car -5 dB) with 0/1/3 false; 12 caught
         * 67/65/58 with 2/1/3; 16 caught 68/66/62 with 3/4/3.
         * Per-keyword boosts (":2", ":3") cost hits and added false wakes.
         */
        fun maxPaths(sensitivity: Float) = 8 + Math.round(sensitivity.coerceIn(0f, 1f) * 8f)

        /** Lower case, apostrophes kept ("hey o'brien"); anything else outside a-z stays and fails tokenizing. */
        private fun norm(s: String) = s.lowercase().replace('\u2019', '\'').replace(Regex("[^\\p{L}' ]"), " ").replace(Regex("\\s+"), " ").trim()

        /**
         * The model is ~6 MB and loads in about a second; it is shared by every engine
         * instance and rebuilt only when the search width changes.
         */
        @Synchronized
        private fun spotter(context: Context, paths: Int): KeywordSpotter {
            spotter?.let { if (spotterPaths == paths) return it }
            // The old one is not released here: another engine's thread may still be
            // decoding with it. Its finalizer frees it once nothing holds it.
            spotter = null
            val cfg = KeywordSpotterConfig(
                featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                modelConfig = OnlineModelConfig(
                    transducer = OnlineTransducerModelConfig(
                        encoder = "$DIR/encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx",
                        decoder = "$DIR/decoder-epoch-12-avg-2-chunk-16-left-64.onnx",
                        joiner = "$DIR/joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx",
                    ),
                    tokens = "$DIR/tokens.txt",
                    numThreads = 1,
                    provider = "cpu",
                ),
                maxActivePaths = paths,
                keywordsFile = "$DIR/keywords.txt",
                keywordsScore = 1.0f,
                keywordsThreshold = 0.25f,
            )
            val t0 = System.currentTimeMillis()
            return KeywordSpotter(context.assets, cfg).also {
                spotter = it
                spotterPaths = paths
                AppLogger.i(TAG, "keyword model loaded in ${System.currentTimeMillis() - t0}ms (paths=$paths)")
            }
        }
    }

    override var isListening = false
        private set

    /**
     * The wake phrase's own keywords and tag. keywords.txt is always loaded (the spotter
     * needs a keyword file, and assets cannot be written), so with another name its
     * hey_isaac hits are dropped, not treated as a wake.
     */
    private val wakeKeywords = keywordsFor(context, phrase, name).orEmpty()
    private val wakeTag = if (wakeKeywords.isEmpty()) FILE_TAG else WakeKeywords.TAG

    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var running = false
    private val arm = Arm()
    private var thread: Thread? = null
    private var onDetected: (() -> Unit)? = null
    private var onFailure: ((String) -> Unit)? = null
    private var micGain = 1.0f

    /**
     * The guided calibration in progress ([WakeCalibration]), or null. While it runs a wake detection counts
     * toward the five tries and does not start a conversation; [onCalibration] gets each step on the main thread.
     */
    @Volatile internal var calibration: WakeCalibration? = null
    @Volatile internal var onCalibration: ((WakeCalibration.Event) -> Unit)? = null

    /** The listening setup the recorder is on now ([WakeRoute.key]); read by the calibration and the clip meta. */
    @Volatile var routeKey = "unknown"
        private set
    @Volatile private var routeKeyChanged = false

    /** Raw mic buffers and level, for the Settings wake test meter. */
    var onBufferReceived: ((ShortArray) -> Unit)? = null
    var onRmsChanged: ((Float) -> Unit)? = null

    /**
     * Extra keywords to spot beside the wake phrase (sherpa keyword syntax, "" for none),
     * polled about once a second so the set follows app state without a restart. A hit on
     * one of these goes to [onKeyword] and the listener keeps running.
     */
    var extraKeywords: (() -> String)? = null
    var onKeyword: ((String) -> Unit)? = null

    /**
     * Mic source for the next start. VOICE_COMMUNICATION while Isaac is talking (barge-in):
     * the platform's echo canceller takes his own voice out on the speaker, so the wake
     * phrase is heard over it. VOICE_RECOGNITION otherwise (no processing, best for the model).
     */
    @Volatile var audioSource = MediaRecorder.AudioSource.VOICE_RECOGNITION

    /**
     * Set with [audioSource] by the barge-in arm for the rig's plain-mic experiment only (test mode, plain-reply-mic-on):
     * this arm listens over a reply on the plain mic. It is traced like an echo-cancelled reply arm, takes no burst or
     * missed-wake capture (the mic hears the reply), and its gain is not filed, so neither gain book learns from it.
     */
    @Volatile var plainReplyArm = false
    @Volatile private var micTag = ""

    /**
     * Talk-over detection while Isaac speaks: called once when the mic hears sustained speech
     * well above its floor (with the echo canceller removing Isaac's own voice). Null = off.
     */
    @Volatile var onSpeech: (() -> Unit)? = null

    /**
     * Set with [onSpeech]. After a talk-over trigger the listener keeps running and judges the burst
     * ([TalkOverConfirm.burst]): a short one is a stop, the wake phrase or noise, a long one a sentence for the
     * recognizer. Called once per trigger; the service stops the listener after it.
     */
    @Volatile var onBurst: ((TalkOverConfirm.BurstEnd) -> Unit)? = null

    /**
     * True when a wake detection at the given time is the assistant's own reply saying the phrase ([SelfWakeGuard]);
     * the detection is then ignored and the listener keeps running. Set by the service.
     */
    @Volatile var selfWake: ((Long) -> Boolean)? = null

    /** The calibration measures one mic at a time; while set, it replaces the device's mic rule. */
    @Volatile var micForce: Mic? = null
    private var forceSeen: Mic? = null

    /**
     * Called when the mic guard finds the device's mic silent and moves this connection to the phone mic; the service saves the
     * device book (the argument is the device id). Called on the listener thread.
     */
    @Volatile var onMicSilent: ((String) -> Unit)? = null

    /** True while the recorder is on the phone mic only because the Bluetooth link was not up yet; it moves when the link is. */
    @Volatile private var movePending = false

    /** Whether the Bluetooth voice link carries audio now (set by the service from [app.wakelark.audio.ConversationAudio]). */
    @Volatile var linkUp: () -> Boolean = { false }

    /** The service saw the outputs change; the listener re-reads its route on the next chunk. */
    fun rereadRoute() { rereadRequested = true }
    @Volatile private var rereadRequested = false

    /** Road-noise filter before the model ([AudioCleanup]); set by the service from the filter mode and the audio route. */
    @Volatile var cleanup = true
    /** Auto filter mode: the filter is also on while the measured noise is high ([NoiseLevel]). */
    @Volatile var filterAuto = false
    /** Auto interrupting: talk-over does not trigger while the measured noise is high; the wake phrase still does. */
    @Volatile var pauseTalkOverInNoise = false
    /** One noise helper for the talk-over pause and the Auto filter; lives with the engine so it keeps its history between replies. */
    private var noise = NoiseLevel()
    /** The device record in force and the mic decision for it, refreshed on every arm and route change. */
    @Volatile private var tuning = TalkOverTuning.DEFAULT
    @Volatile private var decision = MicDecision(Mic.PHONE, MicWhy.DEFAULT)
    @Volatile var deviceId = DeviceBook.PHONE_ID
        private set
    @Volatile var noiseHigh = false
        private set

    fun setSensitivity(value: Float) { sensitivity = value.coerceIn(0f, 1f) }
    fun setMicGain(value: Float) { micGain = value.coerceAtLeast(1.0f) }

    override fun startListening(onWakeWordDetected: () -> Unit, onError: (String) -> Unit) {
        if (isListening) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            onError("RECORD_AUDIO permission not granted")
            return
        }
        // After a detection the old loop may still be releasing its AudioRecord; opening a
        // second one meanwhile can get the new one silenced.
        thread?.let { if (it != Thread.currentThread()) try { it.join(500) } catch (_: InterruptedException) { } }
        onDetected = onWakeWordDetected
        onFailure = onError
        isListening = true
        running = true
        val gen = arm.begin()
        thread = Thread({ loop(gen) }, "kws-wake").also { it.start() }
        AppLogger.i(TAG, "Wake phrase listener armed (on-device, phrase=${if (wakeTag == FILE_TAG) FILE_PHRASE else "custom ${wakeKeywords.split('/').size} spellings"}, paths=${maxPaths(sensitivity)}, gain=${"%.1f".format(micGain)}+auto, filter=${if (cleanup) "on" else "off"})")
    }

    /**
     * The wake recorder records from the mic the device's rule picked ([DeviceBook.decide]): the device's own mic whenever
     * one is connected, the phone mic otherwise, or what the user or a calibration chose. The same choice holds
     * idle and while a reply plays. Android may still keep another mic;
     * the result is read back from `routedDevice` and logged on every arm.
     */
    private fun pinChosenMic(rec: AudioRecord): Boolean? {
        try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager ?: return null
            val inputs = am.getDevices(android.media.AudioManager.GET_DEVICES_INPUTS)
            refreshDevice()
            micPlan = WakeMicChoice.plan(inputs.map { it.type }, decision.mic)
            if (micPlan == WakeMicChoice.Plan.LEAVE_DEFAULT) { movePending = false; return null }
            var target = inputs.firstOrNull { if (micPlan == WakeMicChoice.Plan.PIN_BUILTIN) it.type == WakeMicChoice.TYPE_BUILTIN_MIC else WakeMicChoice.isDeviceMic(it.type) } ?: return null
            // Not before the Bluetooth link is up: a recorder opened on the call link early hears about 1.1 s of nothing.
            // Start on the phone mic and move when the link is connected.
            val builtin = inputs.firstOrNull { it.type == WakeMicChoice.TYPE_BUILTIN_MIC }
            if (micPlan == WakeMicChoice.Plan.PIN_DEVICE && micForce == null &&
                WakeOpenRoute.first(true, target.type, linkUp(), builtin != null) == WakeOpenRoute.First.PHONE_THEN_MOVE) {
                if (!movePending) AppLogger.i(TAG, WakeOpenRoute.LOG_WAIT)
                movePending = true
                micPlan = WakeMicChoice.Plan.PIN_BUILTIN
                target = builtin!!
            } else movePending = false
            pinAttempts++
            return rec.setPreferredDevice(target)
        } catch (e: Exception) { AppLogger.w(TAG, "Wake mic pin failed: ${e.javaClass.simpleName}"); return null }
    }

    /**
     * The guard found the device mic silent while its link was held: this connection moves to the phone mic.
     * The device row records why; the next connect tries the device mic again ([MicGuardState] forgets it when the device goes).
     */
    private fun micSilentFound(rec: AudioRecord, guard: MicGuard) {
        val id = deviceId
        if (id == DeviceBook.PHONE_ID) { guard.reset(); return }
        val now = System.currentTimeMillis()
        MicGuardState.flag(id, now)
        devices.update(id) { it.copy(silentAtMs = now) }
        AppLogger.w(TAG, "${MicGuard.LOG_LINE} (${devices.get(id)?.name ?: id}, no sound above ${"%.0f".format(MicGuard.SILENT_PEAK_DB)} dBFS for ${MicGuard.SILENT_MS / 1000} s)")
        refreshDevice()
        val ok = repin(rec)
        AppLogger.i(TAG, "Wake mic set to ${decision.micLabel} (${decision.whyText { shortDate(it) }}): preferred=${ok ?: "n/a"}")
        guard.reset()
        try { onMicSilent?.invoke(id) } catch (_: Exception) { }
    }

    /** Reads what is connected, picks the device record and the mic decision for it, and applies its gain, filter and thresholds. */
    private fun refreshDevice() {
        val connected = ConnectedDevices.read(context)
        val dev = devices.current(connected)
        val forced = micForce
        app.wakelark.audio.MicGuardState.onConnected(connected.map { it.id })
        decision = if (forced != null) MicDecision(forced, MicWhy.SET_BY_YOU) else devices.decide(dev, connected, app.wakelark.audio.MicGuardState.isSilent(dev.id))
        if (dev.id != deviceId) AppLogger.i(TAG, "Wake device: ${dev.name} (${dev.id}), mic ${decision.micLabel} (${decision.whyText { shortDate(it) }})")
        deviceId = dev.id
        micGain = dev.micGain.coerceAtLeast(1.0f)
        tuning = devices.tuning(dev)
        if (calibration == null) {
            cleanup = WakeFilterPolicy.resolve(dev.filter, AudioRouteProbe.current(context))
            filterAuto = WakeFilterPolicy.noiseMayAdd(dev.filter)
        }
    }

    private fun shortDate(ms: Long): String = java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(ms)
    private var micPlan = WakeMicChoice.Plan.LEAVE_DEFAULT
    private var pinAttempts = 0
    private var repinTries = 0
    private var keptLogged = false

    /** A fresh pin request: the re-pin tries and the "Android kept it" line start over. */
    private fun repin(rec: AudioRecord): Boolean? { repinTries = 0; keptLogged = false; return pinChosenMic(rec) }

    /** The routed device type as of the last [noteRoute] (listener, rereads, openMic), so the per-chunk mic guard does not ask AudioManager every 100 ms. */
    @Volatile private var routedType: Int? = null

    /** Where the recorder really is, as `type:name`, and the setup key for it. */
    private fun noteRoute(rec: android.media.AudioRouting) {
        val d = rec.routedDevice
        routedType = d?.type
        micTag = d?.let { "${it.type}:${it.productName}" } ?: "unknown"
        val key = WakeRoute.key(d?.type, app.wakelark.diag.WakeClips.outputs(context))
        if (d != null) LiveStatus.mic = if (WakeMicChoice.isDeviceMic(d.type)) Mic.DEVICE else Mic.PHONE
        if (key != routeKey) { routeKey = key; routeKeyChanged = true }
    }

    @SuppressLint("MissingPermission")
    private fun openMic(): AudioRecord {
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(audioSource, SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, CHUNK * 4))
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); throw IllegalStateException("microphone unavailable") }
        pinAttempts = 0
        val preferredOk = repin(rec)
        rec.startRecording()
        // Which mic this really is, for the wake clips and the setup key: read back after startRecording,
        // because setPreferredDevice is only a request.
        noteRoute(rec)
        AppLogger.i(TAG, "Wake mic: $micTag")
        // One line on every arm: did the pin hold while the conversation holds the headset?
        val held = app.wakelark.audio.ConversationAudio.holding
        val outcome = WakeMicChoice.outcome(micPlan, rec.routedDevice?.type)
        AppLogger.i(TAG, WakeMicChoice.armLine(micPlan, outcome, preferredOk, held, micTag, "${decision.micLabel}, ${decision.whyText { shortDate(it) }}"))
        if (outcome == WakeMicChoice.Outcome.KEPT_HEADSET || outcome == WakeMicChoice.Outcome.KEPT_PHONE) keptLogged = true
        forceSeen = micForce
        // After a conversation on earbuds the listener re-arms 1-4 s before the headset link
        // drops, so its mic moves from the earbuds to the phone mid-stream.
        rec.addOnRoutingChangedListener({ r ->
            noteRoute(r)
            AppLogger.i(TAG, "Wake mic moved to $micTag")
        }, mainHandler)
        return rec
    }

    /**
     * The listener loop for one arm: opens the microphone, feeds each audio chunk through the filters and the
     * keyword model, adapts the gain, and reports a detection or a failure. gen identifies the arm so a stale
     * loop cannot touch a newer one.
     */
    @SuppressLint("MissingPermission")
    private fun loop(gen: Int) {
        var rec: AudioRecord? = null
        var streams: List<OnlineStream> = emptyList()
        // What this arm learned about its gain, kept in this loop so a late finally cannot read or reset a newer arm's.
        var armGainKey = ""
        var armGainChunks = 0
        var wakeGainDb = 0f
        // Over a reply the mic is the echo-cancelled one: its learned gain is filed apart from the plain wake mic's.
        val overReply = audioSource == MediaRecorder.AudioSource.VOICE_COMMUNICATION
        val plainOverReply = plainReplyArm && audioSource == MediaRecorder.AudioSource.VOICE_RECOGNITION
        try {
            val ks = spotter(context, maxPaths(sensitivity))
            var streamKw = extraKeywords?.invoke().orEmpty()
            streams = newStreams(ks, withWake(streamKw))
            var chunks = 0
            var routeReads = 0
            if (!arm.live(gen)) return
            rec = openMic()
            val pcm = ShortArray(CHUNK)
            val samples = FloatArray(CHUNK)
            var lastRmsPost = 0L
            val level = LevelLog()
            var clean: AudioCleanup? = null
            var cleanWanted = false
            // The noise state and the talk-over floor start fresh on every arm: NoiseLevel used to keep "high"
            // from the last arm, so a reply that began minutes later was judged by stale noise
            // (talk-over was paused for a whole reply by an old reading). Thresholds come from the device record.
            var talkOver = TalkOverGate(tuning.minDb, tuning.aboveFloorDb)
            // A talk-over burst being judged: when it was triggered and when it was last loud; 0 = none.
            var burstAt = 0L
            var burstVoiceAt = 0L
            noise = NoiseLevel(tuning.noiseHighDb)
            noiseHigh = false
            val band = VoiceBand(SAMPLE_RATE)
            // The gain starts where the last arm on this setup ended, or at the calibrated value, not at 0 dB.
            var gainKey = routeKey
            var start = gains.startGain(gainKey, System.currentTimeMillis(), overReply)
            val gain = WakeGain(start.gainDb)
            AppLogger.i(TAG, gains.armLine(gainKey, start, overReply))
            if (plainOverReply) AppLogger.i(TAG, "Wake mic over the reply: plain mic, no echo cancelling (test mode, plain-reply-mic-on); gain from the wake mic, not filed")
            // An over-reply arm that ends with no wake phrase says what its mic heard (ReplyMicTrace).
            val replyTrace = if (overReply || plainOverReply) ReplyMicTrace(gain.gainDb) else null
            // The rig's reply-clips-on: the audio of each trace line, so a missed phrase can be replayed through the model.
            val replyClips = if (replyTrace != null && app.wakelark.testmode.TestMode.replyClips) app.wakelark.diag.KwsWakeClipBuffer(ReplyMicTrace.WINDOW_S) else null
            val clipMeta = { line: String -> "${line.substringBefore(", peak@gain")}, ${Regex("seconds [0-9]+-[0-9]+").find(line)?.value ?: "seconds -"}, route=$routeKey, mic=$micTag, ${if (plainOverReply) "plain" else "echo-cancelled"}" }
            var wakeHeard = false
            wakeGainDb = gain.gainDb
            var gainChunks = 0
            val bursts = SpeechBursts()
            val miss = app.wakelark.diag.MissCapture()
            var readCount = 0L
            val dead = DeadMic()
            val micGuard = MicGuard()
            // Created on first use, not only at loop start: turning on "Save wake audio" does
            // not restart the listener, so a "Missed wake" right after found no audio.
            var clipRing: app.wakelark.diag.KwsWakeClipBuffer? = null
            while (running && arm.live(gen)) {
                val n = rec!!.read(pcm, 0, CHUNK)
                if (n <= 0) { if (n < 0) throw IllegalStateException("mic read error $n"); continue }
                readCount++
                // The route is read again after the recorder has had time to settle, and when the service says the outputs changed
                // (otherwise the arm line can name the car mic while the recorder is on the phone, and the car's gain
                // is applied to a loud phone mic).
                if (rereadRequested || readCount == REREAD_AT_1 || readCount == REREAD_AT_2) {
                    val full = rereadRequested
                    rereadRequested = false
                    noteRoute(rec!!)
                    if (full) {
                        // Devices or their settings changed while listening: that device's gain, thresholds and mic rule now.
                        refreshDevice()
                        talkOver = TalkOverGate(tuning.minDb, tuning.aboveFloorDb)
                        repin(rec!!)
                    }
                }
                if (routeKeyChanged) {
                    // The recorder moved to another mic (earbuds to phone after a conversation): that setup's gain, not this one's.
                    routeKeyChanged = false
                    if (routeKey != gainKey) {
                        if (!plainOverReply) gains.remember(gainKey, gain.gainDb, gainChunks, System.currentTimeMillis(), overReply)
                        gainKey = routeKey
                        start = gains.startGain(gainKey, System.currentTimeMillis(), overReply)
                        gain.reset(start.gainDb)
                        gainChunks = 0
                        AppLogger.i(TAG, gains.armLine(gainKey, start, overReply))
                        // That device's own mic gain, filter and talk-over thresholds, and a fresh noise reading.
                        refreshDevice()
                        talkOver = TalkOverGate(tuning.minDb, tuning.aboveFloorDb)
                        noise = NoiseLevel(tuning.noiseHighDb)
                        noiseHigh = false
                    }
                }
                var sum = 0.0
                for (i in 0 until n) {
                    val v = (pcm[i] * micGain).coerceIn(-32768f, 32767f) / 32768f
                    samples[i] = v
                    sum += v * v
                }
                val chunkDb = (10 * log10(sum / n + 1e-12)).toFloat()
                if (++routeReads % WakeMicChoice.CHECK_EVERY_READS == 0) {
                    val routed = rec!!.routedDevice?.type
                    routedType = routed
                    if (movePending && linkUp()) {
                        movePending = false
                        AppLogger.i(TAG, WakeOpenRoute.LOG_MOVE)
                        val ok = repin(rec!!)
                        AppLogger.i(TAG, "Wake mic move: preferred=${ok ?: "n/a"}")
                        micGuard.reset()
                    } else if (movePending) {
                        // Still waiting for the link: nothing to re-pin.
                    } else if (micForce != forceSeen) {
                        // The calibration moved to the other mic: ask for it now, on the running recorder.
                        forceSeen = micForce
                        val ok = repin(rec!!)
                        AppLogger.i(TAG, "Wake mic set to ${decision.micLabel} for the calibration: preferred=${ok ?: "n/a"}")
                    } else if (WakeMicChoice.needsRepin(routed, micPlan, repinTries)) {
                        repinTries++
                        AppLogger.i(TAG, "Wake mic is on $micTag although ${decision.micLabel} was asked for: pinning again (try $repinTries)")
                        val ok = pinChosenMic(rec!!)
                        AppLogger.i(TAG, "Wake mic re-pin: preferred=${ok ?: "n/a"}")
                    } else if (micPlan != WakeMicChoice.Plan.LEAVE_DEFAULT && WakeMicChoice.outcome(micPlan, routed).let { it == WakeMicChoice.Outcome.KEPT_HEADSET || it == WakeMicChoice.Outcome.KEPT_PHONE } && !keptLogged) {
                        keptLogged = true
                        AppLogger.i(TAG, "Wake mic: Android kept $micTag after $repinTries re-pins although ${decision.micLabel} was asked for; carrying the learned gain on ${routeKey}")
                    }
                }
                onBufferReceived?.invoke(pcm.copyOf(n))
                if (clipRing == null && app.wakelark.diag.WakeClips.enabled) {
                    clipRing = app.wakelark.diag.KwsWakeClipBuffer()
                }
                clipRing?.add(pcm, n)
                replyClips?.add(pcm, n)
                val now = System.currentTimeMillis()
                // The silent device mic guard: fed before the dead-mic skip, because digital silence is what it looks for.
                val guardType = routedType
                val guardWatching = WakeMicChoice.isDeviceMic(guardType) && (guardType != WakeMicChoice.TYPE_BLUETOOTH_SCO || linkUp())
                if (micGuard.add(chunkDb, guardWatching, now) == MicGuard.Verdict.SILENT) {
                    micSilentFound(rec!!, micGuard)
                }
                // Fed before the dead-mic skip, so the trace's seconds stay wall-clock seconds.
                replyTrace?.add(chunkDb, gain.gainDb, routeKey)?.let { line ->
                    AppLogger.i(TAG, line)
                    replyClips?.let { app.wakelark.diag.WakeClips.post(it.snapshot(), "reply-miss", clipMeta(line), rigTest = true); it.clear() }
                }
                when (dead.add(sum == 0.0, now)) {
                    DeadMic.Verdict.SKIP -> continue
                    DeadMic.Verdict.RESUMED -> {
                        AppLogger.i(TAG, "Wake mic was silent for ${dead.lastGapMs} ms ($micTag): decoder restarted")
                        streams.forEach { it.release() }
                        streams = newStreams(ks, withWake(streamKw))
                    }
                    DeadMic.Verdict.REOPEN -> {
                        AppLogger.w(TAG, "Wake mic silent for ${dead.lastGapMs} ms ($micTag): reopening it")
                        try { rec.stop() } catch (_: Exception) { }
                        try { rec.release() } catch (_: Exception) { }
                        rec = null
                        rec = openMic()
                        micGuard.reset()
                        continue
                    }
                    DeadMic.Verdict.LIVE -> Unit
                }
                level.gainDb = gain.gainDb
                level.add(chunkDb, now)
                if (onRmsChanged != null && now - lastRmsPost > 100) {
                    lastRmsPost = now
                    val db = (20 * log10(sqrt(sum / n) + 1e-9)).toFloat() + 60f
                    onRmsChanged?.invoke(db / 3f)
                }
                // Levels above are logged before the filter, so the log shows what the mic heard.
                // Voice-band level, so engine and road rumble below 300 Hz do not count as speech.
                val bandDb = band.levelDb(samples, n)
                gainChunks++
                armGainKey = gainKey; armGainChunks = gainChunks
                wakeGainDb = gain.gainDb
                // Speech bursts for the missed-wake capture and the calibration: only from the plain wake mic, where a burst
                // is the user (over a reply the mic hears the reply).
                if (audioSource == MediaRecorder.AudioSource.VOICE_RECOGNITION && onSpeech == null && !plainOverReply) {
                    bursts.add(readCount, bandDb, chunkDb)?.let { miss.onBurst(it, readCount) }
                }
                val calibrating = calibration
                if (calibrating != null && calibrating.active) {
                    val ev = calibrating.onChunk(readCount, chunkDb, bandDb, now)
                    if (ev != WakeCalibration.Event.NONE) { val cb = onCalibration; mainHandler.post { if (arm.live(gen)) cb?.invoke(ev) } }
                }
                noise.add(bandDb, now)?.let { high ->
                    noiseHigh = high
                    LiveStatus.noisy = high
                    AppLogger.i(TAG, NoiseLevel.logLine(high, pauseTalkOverInNoise))
                }
                val paused = pauseTalkOverInNoise && noise.high
                val pausedReason = if (onSpeech != null && paused) "noise" else null
                if (LiveStatus.talkOverPaused != pausedReason) LiveStatus.talkOverPaused = pausedReason
                onSpeech?.let { cb ->
                    val fired = talkOver.add(bandDb, now)
                    if (fired && !paused) {
                        AppLogger.i(TAG, "Talk-over: speech over the reply (${level.recent()}, voice floor ${"%.0f".format(talkOver.floor())} dBFS)")
                        onSpeech = null
                        if (onBurst != null) { burstAt = now; burstVoiceAt = now }
                        mainHandler.post { if (arm.live(gen)) cb() }
                    }
                }
                val wantClean = cleanup || (filterAuto && noise.high)
                if (wantClean != cleanWanted) {
                    cleanWanted = wantClean
                    clean = if (wantClean) AudioCleanup(levelControl = false) else null
                    if (filterAuto && wantClean && !cleanup) AppLogger.i(TAG, "Road-noise filter on (noise is high)")
                    else if (filterAuto && !wantClean) AppLogger.i(TAG, "Road-noise filter off (noise is normal)")
                }
                gain.apply(samples, n, chunkDb)
                clean?.process(samples, n)
                if (++chunks % 10 == 0) {
                    val want = extraKeywords?.invoke().orEmpty()
                    if (want != streamKw) {
                        streams.forEach { it.release() }
                        streams = newStreams(ks, withWake(want))
                        streamKw = want
                        AppLogger.d(TAG, if (want.isEmpty()) "Extra keywords off" else "Extra keywords on: ${want.split('/').size}")
                    }
                }
                val kw = feed(ks, streams, if (n == CHUNK) samples else samples.copyOf(n))
                if (burstAt != 0L) {
                    if (talkOver.isVoice(bandDb)) burstVoiceAt = now
                    val end = if (kw == TalkOverConfirm.STOP_TAG || kw == wakeTag) TalkOverConfirm.shortEnd(kw, wakeTag)
                        else when (TalkOverConfirm.burst(now - burstAt, burstVoiceAt - burstAt)) {
                            TalkOverConfirm.Burst.LONG -> TalkOverConfirm.BurstEnd.LONG
                            TalkOverConfirm.Burst.SHORT -> TalkOverConfirm.shortEnd(flush(ks, streams), wakeTag)
                            TalkOverConfirm.Burst.WAIT -> null
                        }
                    if (end != null) {
                        AppLogger.i(TAG, "Talk-over burst: $end after ${now - burstAt} ms (loud until ${burstVoiceAt - burstAt} ms, ${level.recent()})")
                        burstAt = 0L
                        streams.forEach { ks.reset(it) }
                        // Opt-in wake clips: the burst and what came before it, so a car run shows what "stop" sounded like.
                        clipRing?.let { app.wakelark.diag.WakeClips.post(it.snapshot(), "talkover-${end.name.lowercase()}", "${level.recent()}, wakegain=${"%.1f".format(gain.gainDb)}, route=$routeKey, mic=$micTag") }
                        val cb = onBurst
                        mainHandler.post { if (arm.live(gen)) cb?.invoke(end) }
                        continue
                    }
                }
                if (kw.isBlank()) continue
                // Either stream heard it: start both over, so the other does not fire on the same words.
                streams.forEach { ks.reset(it) }
                if (kw == FILE_TAG && wakeTag != FILE_TAG) {
                    AppLogger.d(TAG, "Heard \"hey isaac\" with another name set: ignored")
                    continue
                }
                if (kw != wakeTag) {
                    AppLogger.i(TAG, "Keyword detected on-device: '$kw' (${level.recent()})")
                    mainHandler.post { if (arm.live(gen)) onKeyword?.invoke(kw) }
                    continue
                }
                AppLogger.i(TAG, "Wake phrase detected on-device: '$kw' (${level.recent()}, wake gain ${"%.1f".format(gain.gainDb)} dB, $routeKey)")
                val calNow = calibration
                if ((calNow == null || !calNow.active) && selfWake?.invoke(now) == true) {
                    // The reply itself said the phrase (SelfWakeGuard): not the user. Keep listening.
                    AppLogger.i(TAG, "Wake phrase ignored: the reply is saying it (${level.recent()})")
                    continue
                }
                if (calNow != null && calNow.active) {
                    // A calibration try: counted, and the listener keeps running for the next one.
                    val ev = calNow.onDetection(level.peak(), now)
                    if (ev != WakeCalibration.Event.NONE) { val cb = onCalibration; mainHandler.post { if (arm.live(gen)) cb?.invoke(ev) } }
                    continue
                }
                clipRing?.let {
                    val snap = it.snapshot()
                    val settings = "${level.recent()}, paths=${maxPaths(sensitivity)}, gain=$micGain, wakegain=${"%.1f".format(gain.gainDb)}, route=$routeKey, filter=$cleanup, mic=$micTag${if (plainOverReply) " plain-reply-mic" else ""}, out=${app.wakelark.diag.WakeClips.outputs(context)}"
                    app.wakelark.diag.WakeClips.post(snap, if (audioSource == MediaRecorder.AudioSource.VOICE_RECOGNITION && !plainOverReply) "wake" else "wake-over-reply", settings)
                    // Earlier speech bursts in the last 15 s are probably the same phrase said before and missed.
                    if (audioSource == MediaRecorder.AudioSource.VOICE_RECOGNITION && onSpeech == null && !plainOverReply) {
                        for (b in miss.onDetection(readCount, bursts.inBurst)) {
                            val r = miss.slice(b, readCount, snap.size, CHUNK) ?: continue
                            val after = (readCount - b.endChunk) * app.wakelark.diag.MissCapture.CHUNK_MS / 1000f
                            AppLogger.i(TAG, "Likely missed wake: ${b.chunks * 100} ms burst, peak ${"%.0f".format(b.peakDb)} dBFS, ${"%.1f".format(after)} s before this wake")
                            app.wakelark.diag.WakeClips.post(snap.copyOfRange(r.first, r.last + 1), "miss", miss.meta(b, after, settings))
                        }
                    }
                }
                wakeHeard = true
                if (arm.live(gen)) running = false
                mainHandler.post {
                    if (arm.live(gen)) {
                        isListening = false
                        onDetected?.invoke()
                    }
                }
            }
            if (!wakeHeard) replyTrace?.line(routeKey)?.let { line ->
                AppLogger.i(TAG, line)
                replyClips?.let { app.wakelark.diag.WakeClips.post(it.snapshot(), "reply-miss", clipMeta(line), rigTest = true) }
            }
        } catch (e: Throwable) {
            AppLogger.e(TAG, "wake listener failed", e)
            if (arm.live(gen)) running = false
            mainHandler.post {
                if (arm.live(gen)) {
                    isListening = false
                    onFailure?.invoke(e.message ?: "wake listener failed")
                }
            }
        } finally {
            // The gain this arm learned is where the next arm on the same setup starts.
            if (armGainKey.isNotEmpty() && !plainOverReply) gains.remember(armGainKey, wakeGainDb, armGainChunks, System.currentTimeMillis(), overReply)
            // The status belongs to the live arm; a stopped loop that a restart has outlived must not blank it.
            if (arm.live(gen)) LiveStatus.clearListener()
            try { rec?.stop() } catch (_: Exception) { }
            try { rec?.release() } catch (_: Exception) { }
            streams.forEach { try { it.release() } catch (_: Exception) { } }
        }
    }

    /** The wake phrase's keywords (if not the file's) plus the extra ones, in sherpa's "/" syntax. */
    private fun withWake(extra: String) =
        listOf(wakeKeywords, extra, if (onBurst != null) STOP_KEYWORDS else "").filter { it.isNotEmpty() }.joinToString("/")

    /** One chunk into every stream; the first keyword any of them decodes, or "". */
    private fun feed(ks: KeywordSpotter, streams: List<OnlineStream>, chunk: FloatArray): String {
        var kw = ""
        for (st in streams) {
            st.acceptWaveform(chunk, SAMPLE_RATE)
            while (kw.isEmpty() && ks.isReady(st)) { ks.decode(st); kw = ks.getResult(st).keyword }
        }
        return kw
    }

    private val flushSilence = FloatArray((SAMPLE_RATE * TalkOverConfirm.FLUSH_MS / 1000).toInt())

    /** Feeds [TalkOverConfirm.FLUSH_MS] of silence at once so a word that just ended is decoded now; the keyword, or "". */
    private fun flush(ks: KeywordSpotter, streams: List<OnlineStream>): String = feed(ks, streams, flushSilence)

    /**
     * Three streams, offset by 0, 107 and 213 ms (a third of the model's 320 ms block each). Replaying the 41
     * clips of one drive through a model of this loop (temp/wf52/lane-a-bench/live_model.py), shifted
     * to twelve frame alignments that were not the recorded one: of 45 spoken tries one stream heard 14.9, the
     * two streams (0 and 50 ms) 19.3, three streams 26.4 and four (80 ms apart) 28.9, with 1.9, 1.9, 2.7 and 2.3 other
     * detections in the 5.5 minutes of clips. Three is the compromise between hits and the decoding work.
     *
     * Before that: two decoding streams over the same audio, the second half a chunk (50 ms) behind. The
     * model's result depends on where the audio is cut into frames: on 23 real wake clips
     * offsets of 0/25/50/75 ms found 25/28/23/23 wakes, and two streams 50 ms
     * apart found 30. On the synthetic bench, 12 paths: 67/65/58 one stream, 70/69/63 two
     * (clean / car 0 dB / car -5 dB), false wakes 2/1/3 vs 3/2/3 of 236. Twice the decoding
     * work; the model is small.
     */
    private fun newStreams(ks: KeywordSpotter, keywords: String): List<OnlineStream> =
        STREAM_OFFSETS.map { off ->
            ks.createStream(keywords).also { if (off > 0) it.acceptWaveform(FloatArray(off), SAMPLE_RATE) }
        }

    /**
     * Automatic gain before the model, for quiet mics (the phone mic when nothing is
     * connected, the guard's fallback). That mic can hear the speaker 10-20 dB quieter than at a desk
     * (seven minutes of "hey isaac" at peaks of -28 to -45 dBFS, none caught,
     * against -22 to -25 dBFS and 8 of 8 at the desk). On 24 real wake clips made 12 dB quieter
     * the model caught 19 of 30 wakes, and 24 with this gain; at normal level 30 and 32; 18 dB
     * quieter 10 and 15. Synthetic set: hits 70/66/68 vs 69/68/68 (clean / 12 dB quieter / car),
     * false wakes 2/3/1 vs 3/3/1 of 236 (temp/kws/level_bench.py, agc_bench.py).
     * The gain follows the loudest chunk of the last 3 s, pulled toward [TARGET_DB], capped at
     * [MAX_GAIN_DB]; it drops fast and rises slowly, so speech onsets are not clipped.
     */
    internal class WakeGain(startDb: Float = 0f) {
        companion object {
            const val TARGET_DB = -20f
            const val MAX_GAIN_DB = 24f
            private const val WINDOW = 30
        }
        private val peaks = ArrayDeque<Float>()
        var gainDb = startDb.coerceIn(0f, MAX_GAIN_DB)
            private set

        /** The most gain allowed. Fixed at [MAX_GAIN_DB] in the app (in the bench no calibrated or loud-phrase cap beat it at every start gain). */
        var ceilDb = MAX_GAIN_DB

        /** The recorder moved to another setup: start from that setup's gain and forget the old levels. */
        fun reset(startDb: Float) { peaks.clear(); gainDb = startDb.coerceIn(0f, MAX_GAIN_DB) }

        /** [chunkDb] is the chunk's mean power in dBFS, before this gain. */
        fun update(chunkDb: Float): Float {
            peaks.addLast(chunkDb)
            if (peaks.size > WINDOW) peaks.removeFirst()
            val want = (TARGET_DB - peaks.max()).coerceIn(0f, ceilDb.coerceIn(0f, MAX_GAIN_DB))
            gainDb += (want - gainDb) * (if (want < gainDb) 0.3f else 0.05f)
            gainDb = gainDb.coerceAtMost(ceilDb.coerceIn(0f, MAX_GAIN_DB))
            return gainDb
        }

        fun apply(samples: FloatArray, n: Int, chunkDb: Float) {
            val g = Math.pow(10.0, update(chunkDb) / 20.0).toFloat()
            if (g == 1f) return
            for (i in 0 until n) samples[i] = (samples[i] * g).coerceIn(-1f, 1f)
        }
    }

    /**
     * One number per arm. A loop that outlives its stop() (slow model load, a long read) sees a newer
     * number and ends, and its late main-thread posts are dropped, so it cannot touch the arm that replaced it.
     */
    internal class Arm {
        @Volatile private var gen = 0
        fun begin(): Int = ++gen
        fun end() { gen++ }
        fun live(g: Int) = g == gen
    }

    /**
     * Chunks of pure digital silence: the mic delivers zeros while its route changes (earbuds
     * to phone after a conversation) and sometimes for longer (122 five-second windows with a
     * zero chunk in four days of logs, one stretch of 30 s). Feeding zeros cost 3 of 30
     * wakes on the real clips; skipping them and restarting the decoder when sound returns
     * found 31 (temp/kws/zero_bench.py). A dead stretch past [REOPEN_MS] reopens the mic.
     */
    internal class DeadMic {
        enum class Verdict { LIVE, SKIP, RESUMED, REOPEN }
        companion object {
            const val RESTART_CHUNKS = 3   // 300 ms
            const val REOPEN_MS = 3_000L
            const val REOPEN_EVERY_MS = 10_000L
        }
        private var run = 0
        private var since = 0L
        private var lastReopen = Long.MIN_VALUE / 2
        private var restartPending = false
        var lastGapMs = 0L
            private set

        fun add(zero: Boolean, now: Long): Verdict {
            if (zero) {
                if (run++ == 0) since = now
                lastGapMs = now - since + 100
                if (lastGapMs >= REOPEN_MS && now - lastReopen >= REOPEN_EVERY_MS) {
                    lastReopen = now
                    run = 0
                    restartPending = true
                    return Verdict.REOPEN
                }
                return Verdict.SKIP
            }
            val restart = run >= RESTART_CHUNKS || restartPending
            run = 0
            restartPending = false
            return if (restart) Verdict.RESUMED else Verdict.LIVE
        }
    }

    /**
     * What the mic is hearing, for telling "the model missed it" from "the mic never heard
     * it" in the phone log. Chunk levels are dBFS (0 = full scale, quiet room about -60).
     * Every 5 s window whose peak stands 12 dB above its quietest chunk (someone spoke)
     * gets one line; quiet windows log nothing.
     */
    private class LevelLog {
        /** The wake gain in front of the model, set by the loop, so each speech line says what the model got. */
        var gainDb = 0f
        private var windowStart = 0L
        private var peak = -120f
        private var floor = 0f
        private val last = ArrayDeque<Float>()

        fun add(db: Float, now: Long) {
            last.addLast(db)
            if (last.size > 15) last.removeFirst()
            if (windowStart == 0L) windowStart = now
            peak = maxOf(peak, db)
            floor = minOf(floor, db)
            if (now - windowStart >= 5_000) {
                if (peak - floor >= 12f) AppLogger.d(TAG, "Mic heard speech: peak ${"%.0f".format(peak)} dBFS, floor ${"%.0f".format(floor)} dBFS, wake gain ${"%.1f".format(gainDb)} dB")
                windowStart = now
                peak = -120f
                floor = 0f
            }
        }

        /** Loudest chunk of the last 1.5 s (dBFS), what the calibration records for a detection. */
        fun peak() = if (last.isEmpty()) -120f else last.max()

        /** Peak and floor over the last 1.5 s, logged with a detection. */
        fun recent() = if (last.isEmpty()) "no level" else
            "peak ${"%.0f".format(last.max())} dBFS, floor ${"%.0f".format(last.min())} dBFS"
    }

    /** Stops and releases the microphone before returning, so speech recognition can take it. */
    private fun stopInternal(clearCallbacks: Boolean) {
        arm.end()
        running = false
        isListening = false
        val t = thread
        thread = null
        if (t != null && t != Thread.currentThread()) {
            try { t.join(500) } catch (_: InterruptedException) { }
        }
        LiveStatus.clearListener()  // a stopped loop no longer does this itself (its finally only clears a live arm)
        if (clearCallbacks) { onDetected = null; onFailure = null; onKeyword = null; onSpeech = null; onBurst = null }
        AppLogger.i(TAG, "Stopped wake phrase listener")
    }

    override fun stop() = stopInternal(clearCallbacks = true)
    override fun release() = stopInternal(clearCallbacks = true)
    override fun pauseForTts() = stopInternal(clearCallbacks = false)
    override fun resumeFromTts() = Unit
}
