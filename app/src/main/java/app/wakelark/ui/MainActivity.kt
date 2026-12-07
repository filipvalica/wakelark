package app.wakelark.ui

import android.Manifest
import android.content.pm.PackageManager
import android.content.Intent
import android.os.Bundle
import android.view.Menu
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.snackbar.Snackbar
import app.wakelark.R
import app.wakelark.api.ConnectionMonitor
import app.wakelark.util.AppLogger
import app.wakelark.service.VoiceService
import app.wakelark.databinding.ActivityMainBinding
import app.wakelark.settings.SettingsActivity
import app.wakelark.settings.SettingsManager
import app.wakelark.setup.AppPermissions
import app.wakelark.setup.SetupActivity
import app.wakelark.setup.SetupGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * MainActivity: the screen of the assistant. Input row, chat list fed by ChatHistoryManager, state chips from
 * VoiceSessionState. It holds no API client, speech recognizer or voice: a typed message and the mic button go to
 * VoiceService (ACTION_TYPED_TURN, ACTION_VOICE_BUTTON), which runs every turn.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var ui: ActivityMainBinding
    private var audioRouteBadge: AudioRouteBadge? = null
    private lateinit var settingsManager: SettingsManager
    private lateinit var connectionMonitor: ConnectionMonitor
    private lateinit var chatAdapter: ChatAdapter
    private lateinit var chatHistoryManager: ChatHistoryManager

    private val TAG = "MainActivity"
    private val _voiceModeEnabled = MutableStateFlow(true)
    private val voiceModeEnabled: Boolean get() = _voiceModeEnabled.value
    val voiceModeEnabledFlow: StateFlow<Boolean> = _voiceModeEnabled.asStateFlow()

    private var currentLatencyLabel: String = ""
    private var currentVoiceAnnouncement: String = ""
    // Track last-applied accent color to avoid redundant chatHistory saves on every onResume
    private var lastAppliedAccentColor: Int? = null

    private data class UiVoiceState(
        val labelRes: Int,
        val backgroundRes: Int,
        val textColorRes: Int,
        val micTintRes: Int,
        val announcementRes: Int
    )

    private data class UiConnectionState(
        val badgeRes: Int,
        val descriptionRes: Int,
        val backgroundRes: Int,
        val textColorRes: Int,
        val latencyLabel: String
    )

    // Photo picker: no storage permission needed (system picker grants per-photo access).
    private val photoPicker = registerForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(app.wakelark.util.PendingAttachments.MAX_PHOTOS)
    ) { uris -> attachPhotos(uris) }

    /** Downscale off the main thread; the chip updates from PendingAttachments.count. */
    private fun attachPhotos(uris: List<android.net.Uri>) {
        if (uris.isEmpty()) return
        lifecycleScope.launch {
            val before = app.wakelark.util.PendingAttachments.count.value
            val added = withContext(Dispatchers.IO) {
                uris.count { app.wakelark.util.PendingAttachments.add(applicationContext, it) }
            }
            if (added < uris.size) {
                // The limit only when it was reached; otherwise the photo could not be read or decoded.
                val msg = if (before + added >= app.wakelark.util.PendingAttachments.MAX_PHOTOS) "Up to ${app.wakelark.util.PendingAttachments.MAX_PHOTOS} photos per message"
                else "Couldn't read ${uris.size - added} photo(s)"
                Snackbar.make(ui.root, msg, Snackbar.LENGTH_SHORT).show()
            }
        }
    }

    /** "Share to Isaac" from another app lands here (onCreate, or onNewIntent when already open). */
    private fun handleShareIntent(intent: Intent?) {
        val uris: List<android.net.Uri> = when (intent?.action) {
            Intent.ACTION_SEND -> listOfNotNull(
                if (android.os.Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, android.net.Uri::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_STREAM)
            )
            Intent.ACTION_SEND_MULTIPLE ->
                (if (android.os.Build.VERSION.SDK_INT >= 33) intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, android.net.Uri::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)).orEmpty()
            else -> emptyList()
        }
        if (uris.isEmpty()) return
        intent?.action = null // a rotation must not re-attach the same share
        attachPhotos(uris)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShareIntent(intent)
    }

    // Permission request contract for RECORD_AUDIO
    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            startVoiceService()
            sendToVoiceService(VoiceService.ACTION_VOICE_BUTTON) { putExtra(VoiceService.EXTRA_BUTTON_SOURCE, "screen") }
        } else {
            Snackbar.make(ui.root, getString(R.string.microphone_permission_required), Snackbar.LENGTH_LONG).show()
        }
    }

    private val initialRequestLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        // Absent when only the camera was asked for: the mic was already granted.
        val audioGranted = result[Manifest.permission.RECORD_AUDIO]
            ?: (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)

        // Which were granted, so a missing one shows in the log (v30-v31 logged only the mic).
        AppLogger.i("MainActivity", "permission results: " + result.entries.joinToString { "${it.key.substringAfterLast('.')}=${it.value}" })
        if (audioGranted) {
            AppLogger.i("MainActivity", "Permissions granted, starting VoiceService")
            startVoiceService()
        } else {
            AppLogger.w("MainActivity", "Microphone permission denied at startup")
            Snackbar.make(ui.root, getString(R.string.microphone_permission_required_wake_word), Snackbar.LENGTH_INDEFINITE)
                .setAction(R.string.grant) {
                    onMicTap()
                }.show()
        }
    }

    override fun onResume() {
        super.onResume()
        // The assistant may have been renamed in Settings.
        AssistantNameUi.apply(ui.root)
        app.wakelark.setup.OldAppNotice.bind(this)
        // Re-apply night mode in case user changed it in Settings
        val expectedMode = settingsManager.nightMode()
        AppCompatDelegate.setDefaultNightMode(expectedMode)

        applyLatestRuntimeSettings()

        navDrawer.refresh()
        // Re-apply accent color toolbar each time we resume (Settings may have changed it)
        setupToolbar()
        refreshAccentColor()

        // Re-arm wake word listener when app returns from background
        sendToVoiceService(VoiceService.ACTION_REARM_WAKE_WORD)
        // Coming back from another app (Clock, a call) can leave the shown list behind the store.
        syncChatWithStore("resume")
    }

    /**
     * Show the stored transcript. Logs `chat observe: store=N adapter=M` when they differ (so the next drive proves
     * which one lagged) and always resubmits, instead of trusting that the collector delivered the last change.
     */
    private fun syncChatWithStore(reason: String) {
        if (!::chatAdapter.isInitialized || !::chatHistoryManager.isInitialized) return
        val store = chatHistoryManager.load()
        val shown = chatAdapter.currentList.size
        // The view lags the store when the counts differ (messages arrived while away); scroll to the end only then.
        if (store.size != shown) AppLogger.w(TAG, "chat observe: store=${store.size} adapter=$shown ($reason) — shown list lags the store")
        else if (reason == "resume") AppLogger.d(TAG, "chat observe: store=${store.size} adapter=$shown ($reason)")
        chatAdapter.submitList(store) { if (store.size > shown) scrollToBottom() }
    }

    override fun onStart() {
        super.onStart()
        app.wakelark.testmode.TestMode.screenListener = { refreshTestMode() }
        refreshTestMode()
        audioRouteBadge = (audioRouteBadge ?: AudioRouteBadge(this, ui.tvAudioRoute)).also { it.start() }
    }

    /** Test mode (adb only): shows the TEST label, and re-reads voice mode and the chat that adb may have changed under the screen. */
    private fun refreshTestMode() {
        ui.tvTestMode.visibility = if (app.wakelark.testmode.TestMode.runId() != null) View.VISIBLE else View.GONE
        applyLatestRuntimeSettings()
        syncChatWithStore("test mode")
    }

    override fun onStop() {
        super.onStop()
        app.wakelark.testmode.TestMode.screenListener = null
        audioRouteBadge?.stop()
        // No save here. Every append already persists, and saving the adapter's list
        // overwrote the history with whatever the screen held: an empty adapter after a
        // restart wiped it to 0 (twice in one day of testing, 2026-10-24). ChatHistoryManager is the only writer.
    }

    /** The side drawer (NavDrawer), opened by the menu button or a swipe right. */
    private val navDrawer by lazy {
        NavDrawer(this, R.id.nav_chat, onNewSession = { startNewSession() }) { ev ->
            // A touch that starts in the input field is not a swipe (cursor drags).
            android.graphics.Rect().also { ui.etInput.getGlobalVisibleRect(it) }.contains(ev.rawX.toInt(), ev.rawY.toInt())
        }
    }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        navDrawer.watch(ev)
        return super.dispatchTouchEvent(ev)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = ActivityMainBinding.inflate(layoutInflater)
        setContentView(ui.root)
        AssistantNameUi.apply(ui.root)
        android.widget.Toast.makeText(this, "${getString(R.string.app_name)} ${app.wakelark.util.BuildInfo.LABEL}", android.widget.Toast.LENGTH_SHORT).show()

        settingsManager = SettingsManager.getInstance(this)
        val sm = settingsManager
        _voiceModeEnabled.value = sm.isVoiceModeEnabled()
        connectionMonitor = ConnectionMonitor(this)
        chatHistoryManager = ChatHistoryManager(this)

        // setupRecyclerView MUST be called before any coroutine that loads chat history,
        // because observeChatHistory() starts a collect on the StateFlow immediately.
        // Loading chat history from disk is EXPENSIVE (file I/O) — run it off the main thread.
        setupRecyclerView()
        lifecycleScope.launch(Dispatchers.IO) {
            val savedHistory = chatHistoryManager.load()
            if (savedHistory.isNotEmpty()) {
                withContext(Dispatchers.Main) {
                    chatAdapter.submitList(savedHistory)
                    scrollToBottom()
                }
            }
        }
        setupInputRow()
        setupToolbar()
        setupToolbarMenu()
        observeChatHistory()
        observeConnectionState()
        observeVoiceState()

        connectionMonitor.start()
        AppLogger.i("MainActivity", "UI Created")

        // Probe STT availability and warn if missing
        if (!android.speech.SpeechRecognizer.isRecognitionAvailable(this)) {
            Snackbar.make(ui.root,
                getString(R.string.speech_recognition_unavailable),
                Snackbar.LENGTH_LONG).show()
        }

        // A new install goes through the guided setup first (setup/SetupGate). Its permission
        // steps replace the stack of system dialogs below, so those wait until it returns.
        // A recreated screen (rotation, theme) with setup still pending gets the setup's result
        // and runs the checks then; running them here as well asked for permissions twice.
        if (SetupGate.shouldLaunch(sm.isSetupDone(), sm.getStoredServerAddress())) {
            if (savedInstanceState == null) {
                AppLogger.i("MainActivity", "No server saved and setup never finished: opening setup")
                setupLauncher.launch(Intent(this, SetupActivity::class.java))
            }
        } else {
            startupChecks()
        }

        // Welcome message from the assistant on first launch
        if (sm.isFirstRun()) {
            sm.setFirstRunDone()
            chatAdapter.addUserMessage(AssistantNameUi.named(this, R.string.first_run_prompt))
        }
    }

    private fun observeConnectionState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                connectionMonitor.state.collect { state ->
                    updateStatusBar(state)
                }
            }
        }
    }

    private fun observeChatHistory() {
        // The audio cards follow the player (ui/ChatAudio.kt): play/pause, position, download progress.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                ChatAudio.state.collect { if (::chatAdapter.isInitialized) chatAdapter.audioState = it }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                // The chat is the history plus the reply of a typed turn while it streams in (VoiceService fills partialReply).
                combine(chatHistoryManager.observe(), VoiceSessionState.partialReply) { history, partial ->
                    if (partial.isEmpty()) history else history + ChatMessage(text = partial, isUser = false)
                }.collectLatest { shown ->
                    if (shown != chatAdapter.currentList) {
                        if (VoiceSessionState.partialReply.value.isNotEmpty()) chatAdapter.hideTypingIndicator()
                        // submitList diffs asynchronously: scrolling right after it used the OLD
                        // item count, so turns added by the voice service landed below the fold
                        // and the chat looked frozen. Scroll once the list commits.
                        chatAdapter.submitList(shown) { scrollToBottom() }
                    }
                }
            }
        }
    }

    private fun observeVoiceState() {
        // The Sleep timer turned voice mode off while this screen was open: read the stored value again, or the
        // button's cached state would make the next tap turn it off a second time.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                VoiceSessionState.voiceModeOffCount.collect { n -> if (n > 0) applyLatestRuntimeSettings() }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                // Combined flow: voiceModeEnabled + sessionState drives the voice mode button,
                // status chip, empty-state hint, and transient typing affordances.
                combine(
                    _voiceModeEnabled,
                    VoiceSessionState.state
                ) { _, state -> state }
                    .collect { state ->
                        updateVoiceModeButtonState(state)
                        renderVoiceState(state)
                        // Typing indicator while VoiceService works on a turn (spoken, typed or from the mic button).
                        when (state) {
                            is VoiceSessionState.State.Processing -> {
                                val capturedState = state
                                lifecycleScope.launch {
                                    delay(200)
                                    if (VoiceSessionState.state.value == capturedState) {
                                        chatAdapter.showTypingIndicator()
                                        scrollToBottom()
                                    }
                                }
                            }
                            is VoiceSessionState.State.Speaking -> {
                                chatAdapter.showTypingIndicator(ChatAdapter.TypingLabel.SPEAKING)
                                scrollToBottom()
                            }
                            is VoiceSessionState.State.Idle,
                            is VoiceSessionState.State.Error -> {
                                chatAdapter.hideTypingIndicator()
                                // After each reply the transcript is checked against the store.
                                syncChatWithStore("reply")
                            }
                            else -> Unit
                        }
                    }
            }
        }
    }

    private fun uiVoiceStateOf(state: VoiceSessionState.State): UiVoiceState = when (state) {
        VoiceSessionState.State.Idle -> UiVoiceState(R.string.voice_mode_armed, R.drawable.bg_voice_mode_on, R.color.voice_idle_text, R.color.voice_idle_text, R.string.voice_mode_status_armed)
        VoiceSessionState.State.Listening -> UiVoiceState(R.string.voice_mode_listen, R.drawable.bg_vm_listening, R.color.voice_listening_text, R.color.recording_red, R.string.voice_mode_status_listening)
        VoiceSessionState.State.Processing -> UiVoiceState(R.string.voice_mode_think, R.drawable.bg_vm_thinking, R.color.voice_thinking_text, R.color.voice_thinking_text, R.string.voice_mode_status_thinking)
        VoiceSessionState.State.Speaking -> UiVoiceState(R.string.voice_mode_speak, R.drawable.bg_vm_speaking, R.color.voice_speaking_text, R.color.voice_speaking_text, R.string.voice_mode_status_speaking)
        is VoiceSessionState.State.Error -> UiVoiceState(R.string.voice_mode_error, R.drawable.bg_vm_error, R.color.voice_error_text, R.color.error, R.string.voice_mode_status_error)
    }

    // Drives the VM button icon + pill color based on combined voice mode + session state
    private fun updateVoiceModeButtonState(state: VoiceSessionState.State) {
        val iconRes = R.drawable.ic_set_volume_up

        if (!_voiceModeEnabled.value) {
            ui.btnVoiceMode.setBackgroundResource(R.drawable.bg_voice_mode_off)
            ui.btnVoiceMode.setIconResource(iconRes)
            ui.btnVoiceMode.text = getString(R.string.voice_mode_off)
            ui.btnVoiceMode.setTextColor(ContextCompat.getColor(this, R.color.voice_off_text))
            ui.btnVoiceMode.iconTint = android.content.res.ColorStateList.valueOf(ContextCompat.getColor(this, R.color.voice_off_text))
            ui.btnVoiceMode.contentDescription = getString(
                R.string.voice_mode_button_desc,
                getString(R.string.voice_mode_off),
                getString(R.string.voice_mode_toggle_action_on)
            )
            ui.btnVoiceMode.alpha = 0.75f
            ui.btnMic.clearColorFilter()
            return
        }

        val uiState = uiVoiceStateOf(state)
        val labelRes = uiState.labelRes
        val textColor = ContextCompat.getColor(this, uiState.textColorRes)

        ui.btnVoiceMode.setBackgroundResource(uiState.backgroundRes)
        ui.btnVoiceMode.setIconResource(iconRes)
        ui.btnVoiceMode.text = getString(labelRes)
        ui.btnVoiceMode.setTextColor(textColor)
        ui.btnVoiceMode.iconTint = android.content.res.ColorStateList.valueOf(textColor)
        ui.btnVoiceMode.contentDescription = getString(
            R.string.voice_mode_button_desc,
            getString(labelRes),
            getString(R.string.voice_mode_toggle_action_off)
        )
        ui.btnVoiceMode.alpha = 1.0f
    }

    private fun renderVoiceState(state: VoiceSessionState.State) {
        if (!voiceModeEnabled) {
            ui.btnMic.clearColorFilter()
            applyVoiceChip(
                label = getString(R.string.voice_mode_off),
                backgroundRes = R.drawable.bg_voice_mode_off,
                textColorRes = R.color.voice_off_text
            )
            setEmptyVoiceHint(getString(R.string.empty_state_voice_off))
            refreshMicAvailability()
            return
        }

        val uiState = uiVoiceStateOf(state)

        applyVoiceChip(
            label = getString(uiState.labelRes),
            backgroundRes = uiState.backgroundRes,
            textColorRes = uiState.textColorRes
        )
        ui.btnMic.setColorFilter(ContextCompat.getColor(this, uiState.micTintRes))
        setEmptyVoiceHint(
            getString(
                if (state == VoiceSessionState.State.Idle) R.string.empty_state_voice_on else uiState.announcementRes
            ).let { AssistantNameUi.personalize(this, it) }
        )
        val announcement = getString(R.string.voice_announcement_template, AssistantNameUi.named(this, uiState.announcementRes))
        if (announcement != currentVoiceAnnouncement) {
            currentVoiceAnnouncement = announcement
            ui.tvVoiceChip.announceForAccessibility(announcement)
        }
    }

    private fun updateStatusBar(state: ConnectionMonitor.ConnectionState) {
        val uiState = when (state) {
            is ConnectionMonitor.ConnectionState.Connected ->
                UiConnectionState(
                    R.string.connection_badge_connected,
                    R.string.connection_label_connected,
                    R.drawable.bg_status_chip_connected,
                    R.color.status_connected_text,
                    getString(R.string.latency_badge, state.responseTimeMs.toString())
                )
            is ConnectionMonitor.ConnectionState.Connecting ->
                UiConnectionState(
                    R.string.connection_badge_connecting,
                    R.string.connection_label_connecting,
                    R.drawable.bg_status_chip_connecting,
                    R.color.status_connecting_text,
                    ""
                )
            is ConnectionMonitor.ConnectionState.Error ->
                UiConnectionState(
                    R.string.connection_badge_disconnected,
                    R.string.connection_label_disconnected,
                    R.drawable.bg_status_chip_error,
                    R.color.status_error_text,
                    ""
                )
            else ->
                UiConnectionState(
                    R.string.connection_badge_unknown,
                    R.string.connection_label_unknown,
                    R.drawable.bg_status_chip_neutral,
                    R.color.status_unknown_text,
                    ""
                )
        }

        ui.tvConnectionStatus.text = getString(uiState.badgeRes)
        ui.tvConnectionStatus.contentDescription = AssistantNameUi.named(this, uiState.descriptionRes)
        ui.tvConnectionStatus.background = null
        ui.tvConnectionStatus.setTextColor(ContextCompat.getColor(this, uiState.textColorRes))
        currentLatencyLabel = uiState.latencyLabel
        updateSecondaryStatus()
    }

    private fun updateSecondaryStatus() {
        if (currentLatencyLabel.isBlank()) {
            ui.tvLatency.visibility = View.GONE
            return
        }
        ui.tvLatency.visibility = View.VISIBLE
        ui.tvLatency.text = currentLatencyLabel
        ui.tvLatency.contentDescription = currentLatencyLabel
        ui.tvLatency.setTextColor(ContextCompat.getColor(this, R.color.latency_text))
    }

    private fun startVoiceService() {
        try {
            val serviceIntent = Intent(this, app.wakelark.service.VoiceService::class.java).apply {
                action = app.wakelark.service.VoiceService.ACTION_START
            }
            startForegroundService(serviceIntent)
        } catch (e: Exception) {
            AppLogger.e("MainActivity", "Failed to start VoiceService", e)
        }
    }

    /**
     * After setup (finished or backed out of), or straight away when it is not needed: the
     * "no server" hint, then the permissions and the voice service.
     */
    private val setupLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        startupChecks()
    }

    private fun startupChecks() {
        val sm = settingsManager
        if (!sm.isConfigured()) {
            Snackbar.make(ui.root,
                getString(R.string.gateway_not_configured),
                Snackbar.LENGTH_LONG)
                .setAction(R.string.setup_open) {
                    // Through the launcher, so the service starts once setup has the microphone.
                    setupLauncher.launch(Intent(this, SetupActivity::class.java))
                }
                .show()
        }
        requestInitialPermissions()
    }

    private fun requestInitialPermissions() {
        val permissions = mutableListOf<String>()
        // Setup offered every optional group with its reason; asking again here, as bare
        // system dialogs, would undo a deliberate Skip. Settings has the buttons.
        val setupDone = settingsManager.isSetupDone()

        // Microphone is mandatory for the background service
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED) {
            permissions.add(Manifest.permission.RECORD_AUDIO)
        }

        // Notification permission for Android 13+
        if (!setupDone && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
                permissions.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        // Camera, calls, texts and location are no longer asked here: each is asked the
        // first time a command needs it, with the reason (service/VoiceService.askPermissionNow).

        if (permissions.isNotEmpty()) {
            initialRequestLauncher.launch(permissions.toTypedArray())
        } else {
            // Already have permissions, start service
            startVoiceService()
        }
    }

    private fun setupRecyclerView() {
        val userBubbleColor = try {
            android.graphics.Color.parseColor(settingsManager.getUserAccentColor())
        } catch (_: Exception) {
            android.graphics.Color.parseColor("#C75C1A")
        }
        chatAdapter = ChatAdapter(
            onListChanged = { isEmpty ->
                ui.emptyStateContainer.visibility = if (isEmpty) View.VISIBLE else View.GONE
            },
            userBubbleColor = userBubbleColor
        )
        ui.rvMessages.apply {
            adapter = chatAdapter
            layoutManager = LinearLayoutManager(this@MainActivity).apply {
                stackFromEnd = true
            }
            itemAnimator = null  // Disable animations for smooth streaming updates
        }
        // Chat history is loaded asynchronously after this call (see onCreate()).
        // observeChatHistory() already handles displaying saved history via the StateFlow.
    }

    private fun setupToolbarMenu() {
        // The active skill profile (api/Profiles) is named in the header while it runs.
        lifecycleScope.launch {
            repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                app.wakelark.api.Profiles.active.collect { name ->
                    ui.tvProfile.text = name.orEmpty()
                    ui.tvProfile.visibility = if (name == null) View.GONE else View.VISIBLE
                }
            }
        }
        navDrawer.install()
        ui.btnDrawer.setOnClickListener { navDrawer.open() }
    }

    private fun startNewSession() {
        settingsManager.clearSessionForNewConversation()
        if (::chatHistoryManager.isInitialized) chatHistoryManager.clear()
        android.widget.Toast.makeText(this, R.string.btn_new_session_summary, android.widget.Toast.LENGTH_SHORT).show()
    }

    /**
     * Refresh user bubble accent color from SettingsManager.
     * Called on resume so bubble color updates immediately when returning from Settings.
     * When the accent changed, clears the adapter and reloads from ChatHistoryManager (read-only) so every bubble rebinds; always retints the send button.
     */
    private fun refreshAccentColor() {
        val accentHex = try {
            settingsManager.getUserAccentColor()
        } catch (_: Exception) {
            SettingsManager.DEFAULT_ACCENT_COLOR
        }
        val newColor = try {
            android.graphics.Color.parseColor(accentHex)
        } catch (_: Exception) {
            android.graphics.Color.parseColor(SettingsManager.DEFAULT_ACCENT_COLOR)
        }

        // Force full rebind: clear the adapter and reload from the history store, which
        // bypasses DiffUtil so every bubble picks up the new accent color. It used to SAVE
        // the adapter's list first, and on a fresh start that list was empty, which wiped
        // the history. Read-only now.
        // Every resume used to clear and reload the chat, so leaving camera mode showed an empty
        // chat for a while. Only a changed color needs the rebind.
        // The send button wears the accent like the user's bubbles (v68: it was a fixed blue, @color/accent, whatever the accent).
        ui.btnSend.backgroundTintList = android.content.res.ColorStateList.valueOf(newColor)
        if (newColor == lastAppliedAccentColor) return
        // The drawer, empty state and other themed views took the accent when the screen was made: rebuild it.
        if (lastAppliedAccentColor != null) { recreate(); return }
        lastAppliedAccentColor = newColor
        chatAdapter.submitList(null)  // synchronous clear
        chatAdapter.updateUserBubbleColor(newColor)
        if (!::chatHistoryManager.isInitialized) return
        lifecycleScope.launch(Dispatchers.IO) {
            val history = chatHistoryManager.load()
            withContext(Dispatchers.Main) {
                chatAdapter.submitList(history) { scrollToBottom() }
            }
        }
    }

    private fun setupToolbar() {
        // Plain header like the Claude app: the bar takes the screen background, and the
        // accent colour stays on the user's bubbles and the send button.
        val tv = android.util.TypedValue()
        if (theme.resolveAttribute(android.R.attr.colorBackground, tv, true)) {
            window.statusBarColor = tv.data
        }
    }

    private fun setupInputRow() {
        // Send button click
        ui.btnSend.setOnClickListener {
            sendMessage()
        }

        // Photos ride on the next message, typed or spoken (PendingAttachments).
        ui.btnCameraMode.setOnClickListener {
            startActivity(android.content.Intent(this, app.wakelark.camera.CameraActivity::class.java))
        }
        ui.btnAttach.setOnClickListener {
            photoPicker.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
        ui.tvAttachment.setOnClickListener { app.wakelark.util.PendingAttachments.clear() }
        lifecycleScope.launch {
            app.wakelark.util.PendingAttachments.count.collect { n ->
                ui.tvAttachment.visibility = if (n > 0) android.view.View.VISIBLE else android.view.View.GONE
                ui.tvAttachment.text = if (n == 1) "1 photo attached · tap to remove" else "$n photos attached · tap to remove"
            }
        }
        handleShareIntent(intent)

        // Keyboard "Send" action (IME)
        ui.etInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                hideKeyboard()
                sendMessage()
                true
            } else {
                false
            }
        }

        // Mic button: the same press as the headset button (VoiceService decides: listen, interrupt or cancel)
        ui.btnMic.setOnClickListener {
            onMicTap()
        }

        // Voice mode toggle — tap to enable/disable voice/audio
        ui.btnVoiceMode.setOnClickListener {
            _voiceModeEnabled.value = !_voiceModeEnabled.value
            settingsManager.setVoiceModeEnabled(_voiceModeEnabled.value)
            updateVoiceModeButton()
            val msg = if (_voiceModeEnabled.value) getString(R.string.voice_mode_snackbar_on) else getString(R.string.voice_mode_snackbar_off)
            Snackbar.make(ui.root, msg, Snackbar.LENGTH_SHORT).show()
            AppLogger.i(TAG, "Voice mode toggled: voiceModeEnabled=${_voiceModeEnabled.value}")
            // Tell VoiceService to stop/start wake word based on voice mode
            val intent = android.content.Intent(this, app.wakelark.service.VoiceService::class.java).apply {
                action = app.wakelark.service.VoiceService.ACTION_VOICE_MODE_CHANGED
                putExtra(app.wakelark.service.VoiceService.EXTRA_VOICE_MODE_ENABLED, _voiceModeEnabled.value)
            }
            this.startService(intent)
        }

        // Send is enabled only with text in the field
        ui.etInput.doAfterTextChanged {
            updateSendButtonState()
        }
        // Initialize voice mode button state
        updateVoiceModeButton()
        updateSendButtonState()
    }

    private fun onMicTap() {
        if (!voiceModeEnabled) {
            Snackbar.make(ui.root, getString(R.string.voice_mode_off_message), Snackbar.LENGTH_SHORT).show()
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            sendToVoiceService(VoiceService.ACTION_VOICE_BUTTON) { putExtra(VoiceService.EXTRA_BUTTON_SOURCE, "screen") }
        } else {
            requestPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    /** Typed text goes to VoiceService, which routes it like a spoken utterance and queues it behind a reply in progress. */
    private fun sendMessage() {
        val text = ui.etInput.text?.toString()?.trim() ?: ""

        // Guard: empty input (a photo on its own is a valid message)
        if (text.isBlank() && app.wakelark.util.PendingAttachments.count.value == 0) {
            ui.etInput.error = getString(R.string.enter_message)
            return
        }
        // Guard: API not configured
        if (settingsManager.getServerUrl().isBlank()) {
            Snackbar.make(
                ui.root,
                getString(R.string.configure_gateway_first),
                Snackbar.LENGTH_LONG
            ).setAction(R.string.settings) {
                startActivity(Intent(this, SettingsActivity::class.java))
            }.show()
            return
        }
        val state = VoiceSessionState.state.value
        if (state == VoiceSessionState.State.Processing || state == VoiceSessionState.State.Speaking) {
            Snackbar.make(ui.root, AssistantNameUi.named(this, R.string.message_queued), Snackbar.LENGTH_SHORT).show()
        }
        ui.etInput.text?.clear()
        hideKeyboard()
        sendToVoiceService(VoiceService.ACTION_TYPED_TURN) { putExtra(VoiceService.EXTRA_TYPED_TEXT, text) }
    }

    private fun scrollToBottom() {
        val itemCount = chatAdapter.itemCount
        if (itemCount > 0) {
            ui.rvMessages.smoothScrollToPosition(itemCount - 1)
        }
    }

    private fun refreshMicAvailability() {
        val micEnabled = voiceModeEnabled
        ui.btnMic.isEnabled = micEnabled
        ui.btnMic.alpha = if (micEnabled) 1.0f else 0.5f
        // The crossed-out mic of the same icon family; the half alpha above is the only dimming (v68: a grey filter on top doubled it).
        ui.btnMic.setImageResource(if (micEnabled) R.drawable.ic_set_mic else R.drawable.ic_chat_mic_off)
    }

    private fun hideKeyboard() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        currentFocus?.let { imm.hideSoftInputFromWindow(it.windowToken, 0) }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::connectionMonitor.isInitialized) connectionMonitor.shutdown()
    }

    private fun sendToVoiceService(action: String, extras: Intent.() -> Unit = {}) {
        try {
            startService(Intent(this, VoiceService::class.java).apply { this.action = action; extras() })
        } catch (e: Exception) {
            AppLogger.e("MainActivity", "Failed to send action $action to VoiceService", e)
        }
    }

    private fun applyLatestRuntimeSettings() {
        _voiceModeEnabled.value = settingsManager.isVoiceModeEnabled()
        updateVoiceModeButton()
    }

    // Re-renders the VM button and the mic; the callers have already read or written the stored value.
    private fun updateVoiceModeButton() {
        refreshMicAvailability()
        // VM button driven by observeVoiceState() combined flow; also call directly for sync
        updateVoiceModeButtonState(VoiceSessionState.state.value)
    }

    private fun updateSendButtonState(inputEnabled: Boolean = ui.etInput.isEnabled) {
        val enabled = inputEnabled && !ui.etInput.text.isNullOrBlank()
        ui.btnSend.isEnabled = enabled
        ui.btnSend.alpha = if (enabled) 1.0f else 0.45f
    }

    private fun setEmptyVoiceHint(message: String) {
        ui.tvEmptyVoiceHint.text = message
    }

    private fun applyVoiceChip(label: String, backgroundRes: Int, textColorRes: Int) {
        ui.tvVoiceChip.text = label
        ui.tvVoiceChip.background = null
        ui.tvVoiceChip.setTextColor(ContextCompat.getColor(this, textColorRes))
        ui.tvVoiceChip.contentDescription = label
    }
}
