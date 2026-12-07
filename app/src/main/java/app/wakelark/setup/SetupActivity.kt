package app.wakelark.setup

import android.Manifest
import android.app.ActivityManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import app.wakelark.R
import app.wakelark.audio.AudioRouteProbe
import app.wakelark.audio.WakeFilterPolicy
import app.wakelark.api.HealthProbe
import app.wakelark.service.VoiceService
import app.wakelark.settings.AssistantName
import app.wakelark.settings.MessageSharingChange
import app.wakelark.settings.SettingsManager
import app.wakelark.texts.MessageListener
import app.wakelark.ui.AssistantNameUi
import app.wakelark.util.AppLogger
import app.wakelark.wakeword.WakeTest
import app.wakelark.wakeword.WakeWordEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The guided setup: one step per page, driven by [SetupFlow] (SetupSteps.kt), which decides
 * what shows, what is done and what holds the user back. Opened by MainActivity on a new
 * install (SetupGate) and from Settings, "Run setup again".
 *
 * Each permission and system page uses the same helpers as Settings and MainActivity
 * (AppPermissions, WakeTest, MessageSharingChange, AssistantNameUi.nameStatus), so a step
 * here grants exactly what the button in Settings would.
 *
 * State that survives rotation: the step, the last connection test and its line, the wake
 * test's count, and which permissions Android will no longer ask for. The fields keep their
 * own text. A wake test that is running stops with the screen (onStop) rather than keep the
 * microphone open behind a recreated page.
 */
class SetupActivity : AppCompatActivity() {
    private lateinit var sm: SettingsManager
    private var step = SetupStep.WELCOME
    /**
     * The last Test connection: "<url> <token>" it ran on, its line, and whether it passed.
     * Shown and counted only while the fields still hold that address and token, so editing
     * either makes the server untested again. Never cleared on render: right after a rotation
     * the fields are briefly empty until Android restores them.
     */
    private var resultKey: String? = null
    private var resultLine: CharSequence = ""
    private var resultOk = false
    private var serverJob: Job? = null
    private var wakeEngine: WakeWordEngine? = null
    private var wakeJob: Job? = null
    private var wakeHits = 0
    private var wakeHeard = false
    private var pausedService = false
    /** Steps (or "TEXTS_SMS") where Android said no and will not show its dialog again: the button opens the app's page instead. */
    private val refused = mutableSetOf<String>()
    /** Launches per step that ended without a grant: one dismissed dialog is not yet "Android will not ask again". */
    private val denials = mutableMapOf<String, Int>()
    private var askingFor: String? = null
    private var askedPermissions: List<String> = emptyList()

    private lateinit var progress: LinearProgressIndicator
    private lateinit var scroll: ScrollView
    private lateinit var tvStep: TextView
    private lateinit var tvTitle: TextView
    private lateinit var tvWhy: TextView
    private lateinit var inputServer: TextInputEditText
    private lateinit var inputToken: TextInputEditText
    private lateinit var tvUrlPreview: TextView
    private lateinit var tvServerResult: TextView
    private lateinit var btnTest: MaterialButton
    private lateinit var layoutName: TextInputLayout
    private lateinit var inputName: TextInputEditText
    private lateinit var tvNameStatus: TextView
    private lateinit var tvPermBody: TextView
    private lateinit var btnPerm: MaterialButton
    private lateinit var tvPermStatus: TextView
    private lateinit var btnTextsRead: MaterialButton
    private lateinit var tvTextsRead: TextView
    private lateinit var btnTextsSend: MaterialButton
    private lateinit var tvTextsSend: TextView
    private lateinit var radioSharing: RadioGroup
    private lateinit var btnWake: MaterialButton
    private lateinit var meter: SeekBar
    private lateinit var tvWakeResult: TextView
    private lateinit var tvWakeTip: TextView
    private lateinit var tvTries: TextView
    private lateinit var btnNotifications: MaterialButton
    private lateinit var tvNotifications: TextView
    private lateinit var groupNotifications: View
    private lateinit var btnBattery: MaterialButton
    private lateinit var tvBattery: TextView
    private lateinit var btnDnd: MaterialButton
    private lateinit var tvDnd: TextView
    private lateinit var btnBack: MaterialButton
    private lateinit var btnForward: MaterialButton
    private lateinit var panels: Map<SetupStep, View>

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        AppLogger.i(TAG, "setup ${askingFor}: " + result.entries.joinToString { "${it.key.substringAfterLast('.')}=${it.value}" })
        val key = askingFor
        if (key != null) {
            if (AppPermissions.allGranted(this, askedPermissions)) denials.remove(key) else denials[key] = (denials[key] ?: 0) + 1
            if (AppPermissions.permanentlyRefused(this, askedPermissions, denials[key] ?: 0)) refused.add(key)
        }
        askingFor = null
        render()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // MainActivity or Settings opened this, so the settings object already exists; no
        // background init is needed here.
        sm = SettingsManager.getInstance(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_setup)
        bindViews()

        if (savedInstanceState == null) {
            // getServerAddress includes a personal build's default, so a reinstall starts prefilled.
            inputServer.setText(sm.getServerAddress())
            inputToken.setText(sm.getApiToken())
            inputName.setText(sm.getAssistantName())
            radioSharing.check(MessageSharingChange.radioFor(sm.getMessageSharing()))
            AppLogger.i(TAG, "setup opened (done before: ${sm.isSetupDone()})")
        } else {
            step = savedInstanceState.getString(STATE_STEP)?.let { s -> SetupStep.entries.firstOrNull { it.name == s } } ?: SetupStep.WELCOME
            resultKey = savedInstanceState.getString(STATE_TESTED)
            resultLine = savedInstanceState.getCharSequence(STATE_SERVER_LINE) ?: ""
            resultOk = savedInstanceState.getBoolean(STATE_SERVER_OK)
            wakeHits = savedInstanceState.getInt(STATE_WAKE_HITS)
            wakeHeard = savedInstanceState.getBoolean(STATE_WAKE_HEARD)
            tvWakeResult.text = savedInstanceState.getCharSequence(STATE_WAKE_LINE) ?: ""
            tvWakeTip.visibility = if (savedInstanceState.getBoolean(STATE_WAKE_TIP)) View.VISIBLE else View.GONE
            savedInstanceState.getStringArrayList(STATE_REFUSED)?.let { refused.addAll(it) }
            savedInstanceState.getStringArrayList(STATE_DENIALS)?.forEach { e ->
                e.substringBefore('=').let { k -> e.substringAfter('=').toIntOrNull()?.let { denials[k] = it } }
            }
        }
        setupListeners()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = goBack()
        })
        render()
    }

    private fun bindViews() {
        progress = findViewById(R.id.setup_progress)
        scroll = findViewById(R.id.setup_scroll)
        tvStep = findViewById(R.id.tv_setup_step)
        tvTitle = findViewById(R.id.tv_setup_title)
        tvWhy = findViewById(R.id.tv_setup_why)
        inputServer = findViewById(R.id.input_setup_server)
        inputToken = findViewById(R.id.input_setup_token)
        tvUrlPreview = findViewById(R.id.tv_setup_url_preview)
        tvServerResult = findViewById(R.id.tv_setup_server_result)
        btnTest = findViewById(R.id.btn_setup_test)
        layoutName = findViewById(R.id.layout_setup_name)
        inputName = findViewById(R.id.input_setup_name)
        tvNameStatus = findViewById(R.id.tv_setup_name_status)
        tvPermBody = findViewById(R.id.tv_setup_perm_body)
        btnPerm = findViewById(R.id.btn_setup_perm)
        tvPermStatus = findViewById(R.id.tv_setup_perm_status)
        btnTextsRead = findViewById(R.id.btn_setup_texts_read)
        tvTextsRead = findViewById(R.id.tv_setup_texts_read)
        btnTextsSend = findViewById(R.id.btn_setup_texts_send)
        tvTextsSend = findViewById(R.id.tv_setup_texts_send)
        radioSharing = findViewById(R.id.radio_share_messages)
        btnWake = findViewById(R.id.btn_setup_wake)
        meter = findViewById(R.id.setup_level_meter)
        tvWakeResult = findViewById(R.id.tv_setup_wake_result)
        tvWakeTip = findViewById(R.id.tv_setup_wake_tip)
        tvTries = findViewById(R.id.tv_setup_tries)
        btnNotifications = findViewById(R.id.btn_setup_notifications)
        tvNotifications = findViewById(R.id.tv_setup_notifications)
        groupNotifications = findViewById(R.id.group_setup_notifications)
        btnBattery = findViewById(R.id.btn_setup_battery)
        tvBattery = findViewById(R.id.tv_setup_battery)
        btnDnd = findViewById(R.id.btn_setup_dnd)
        tvDnd = findViewById(R.id.tv_setup_dnd)
        btnBack = findViewById(R.id.btn_setup_back)
        btnForward = findViewById(R.id.btn_setup_forward)
        val permission = findViewById<View>(R.id.panel_permission)
        panels = mapOf(
            SetupStep.WELCOME to findViewById(R.id.panel_welcome),
            SetupStep.SERVER to findViewById(R.id.panel_server),
            SetupStep.MICROPHONE to permission,
            SetupStep.BACKGROUND to findViewById(R.id.panel_background),
            SetupStep.TEXTS to findViewById(R.id.panel_texts),
            SetupStep.ASSISTANT to permission,
            SetupStep.WAKE_TEST to findViewById(R.id.panel_wake),
            SetupStep.DONE to findViewById(R.id.panel_done),
        )
    }

    private fun setupListeners() {
        inputServer.doAfterTextChanged { render() }
        inputToken.doAfterTextChanged { render() }
        inputName.doAfterTextChanged { render() }
        btnTest.setOnClickListener { testConnection() }
        btnPerm.setOnClickListener { onPermissionButton() }
        btnNotifications.setOnClickListener { request("NOTIFICATIONS", AppPermissions.notificationPermission()) }
        btnBattery.setOnClickListener { AppPermissions.requestBatteryExemption(this) }
        btnDnd.setOnClickListener { AppPermissions.openDndAccess(this) }
        btnTextsRead.setOnClickListener {
            // Android grants notification access only on its own page.
            try { startActivity(MessageListener.accessSettingsIntent()) } catch (e: Exception) { AppLogger.w(TAG, "no listener settings: ${e.message}") }
        }
        btnTextsSend.setOnClickListener { request("TEXTS_SMS", AppPermissions.TEXTS) }
        // Takes effect at once, like Settings: it is read on every message and every turn.
        radioSharing.setOnCheckedChangeListener { _, id -> MessageSharingChange.apply(this, sm, MessageSharingChange.fromRadio(id)) }
        btnWake.setOnClickListener { startWakeTest() }
        btnBack.setOnClickListener { goBack() }
        btnForward.setOnClickListener { goForward() }
    }

    override fun onResume() {
        super.onResume()
        // A permission, notification access, the battery exemption or the assistant app may
        // have been changed on a system page.
        render()
        OldAppNotice.bind(this)
    }

    override fun onPause() {
        // Leaving setup or switching apps must not lose a name typed on the wake test page.
        keepTypedName()
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        if (wakeEngine != null) {
            stopWakeTest()
            tvWakeResult.text = ""
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_STEP, step.name)
        outState.putString(STATE_TESTED, resultKey)
        outState.putCharSequence(STATE_SERVER_LINE, resultLine)
        outState.putBoolean(STATE_SERVER_OK, resultOk)
        outState.putInt(STATE_WAKE_HITS, wakeHits)
        outState.putBoolean(STATE_WAKE_HEARD, wakeHeard)
        outState.putCharSequence(STATE_WAKE_LINE, tvWakeResult.text)
        outState.putBoolean(STATE_WAKE_TIP, tvWakeTip.visibility == View.VISIBLE)
        outState.putStringArrayList(STATE_REFUSED, ArrayList(refused))
        outState.putStringArrayList(STATE_DENIALS, ArrayList(denials.map { "${it.key}=${it.value}" }))
    }

    override fun onDestroy() {
        stopWakeTest()
        super.onDestroy()
    }

    // ---- state ----

    private fun typedUrl() = SettingsManager.resolveBaseUrl(inputServer.text?.toString().orEmpty(), "")
    private fun typedToken() = inputToken.text?.toString()?.trim().orEmpty()
    private fun serverKey() = "${typedUrl()} ${typedToken()}"
    private fun typedName() = inputName.text?.toString().orEmpty()

    private fun status(): SetupStatus = SetupStatus(
        serverAddressValid = typedUrl().isNotBlank(),
        serverTested = resultOk && resultKey == serverKey(),
        nameValid = typedName().isBlank() || AssistantName.clean(typedName()) != null,
        micGranted = AppPermissions.granted(this, Manifest.permission.RECORD_AUDIO),
        notificationsApply = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
        notificationsGranted = AppPermissions.allGranted(this, AppPermissions.notificationPermission()),
        listenerAccess = MessageListener.hasAccess(this),
        smsGranted = AppPermissions.allGranted(this, AppPermissions.TEXTS),
        batteryExempt = AppPermissions.batteryExempt(this),
        isAssistant = app.wakelark.button.VoiceButton.isAssistant(this),
        wakeHeard = wakeHeard,
    )

    // ---- navigation ----

    private fun goBack() {
        keepTypedName()
        val prev = SetupFlow.previous(step, status())
        if (prev == null) {
            // Back on the first page leaves setup; MainActivity opens it again next time if
            // the server is still missing.
            AppLogger.i(TAG, "setup left at ${step.name}")
            finish()
            return
        }
        show(prev)
    }

    private fun goForward() {
        val s = status()
        if (SetupFlow.blocked(step, s)) return
        when (step) {
            SetupStep.SERVER -> {
                sm.setServerAddress(inputServer.text?.toString().orEmpty())
                sm.setApiToken(typedToken())
                // Leaving setup part way must not leave the running service on the old address.
                refreshService()
                // While a test runs the dialog would only offer a second one: wait for the result.
                if (serverJob?.isActive == true) return
                if (SetupFlow.confirmBeforeLeaving(step, s)) {
                    MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.setup_server_untested_title)
                        .setMessage(R.string.setup_server_untested_body)
                        .setNegativeButton(R.string.setup_test_connection) { _, _ -> testConnection() }
                        .setPositiveButton(R.string.setup_continue) { _, _ -> SetupFlow.next(SetupStep.SERVER, status())?.let { show(it) } }
                        .show()
                    return
                }
            }
            SetupStep.WAKE_TEST -> saveName()
            SetupStep.DONE -> { finishSetup(); return }
            else -> Unit
        }
        SetupFlow.next(step, s)?.let { show(it) }
    }

    private fun show(next: SetupStep) {
        stopWakeTest()
        hideKeyboard()
        step = next
        AppLogger.i(TAG, "setup step ${next.name}")
        render()
        scroll.scrollTo(0, 0)
    }

    private fun keepTypedName() {
        if (step == SetupStep.WAKE_TEST && status().nameValid) saveName()
    }

    private fun saveName() {
        val typed = typedName()
        if (typed.isBlank() || AssistantName.clean(typed) == sm.getAssistantName()) return
        if (sm.setAssistantName(typed)) {
            AppLogger.i(TAG, "assistant name set in setup")
            refreshService()
        }
    }

    private fun finishSetup() {
        val missing = SetupFlow.missingRequired(status())
        if (missing.isNotEmpty()) {
            // A permission can be revoked from the system page while setup is open.
            Toast.makeText(this, getString(R.string.setup_missing_required, getString(titleFor(missing.first()))), Toast.LENGTH_LONG).show()
            show(missing.first())
            return
        }
        // A fresh first run turns listening on (the microphone is required to get here). Running
        // setup again, or finishing it after an upgrade, keeps the user's own choice, voice-button-only included.
        if (SetupFlow.turnsListeningOn(sm.isSetupDone(), sm.isUpgradedInstall())) sm.setVoiceModeEnabled(true)
        sm.setSetupDone()
        AppLogger.i(TAG, "setup finished")
        if (serviceRunning()) {
            refreshService()
            sendToService(Intent(this, VoiceService::class.java).setAction(VoiceService.ACTION_VOICE_MODE_CHANGED)
                .putExtra(VoiceService.EXTRA_VOICE_MODE_ENABLED, true))
        } else if (callingActivity == null) {
            // Opened from Settings: no MainActivity result will start the service.
            try {
                startForegroundService(Intent(this, VoiceService::class.java).setAction(VoiceService.ACTION_START))
            } catch (e: Exception) { AppLogger.e(TAG, "could not start the voice service", e) }
        }
        setResult(RESULT_OK)
        finish()
    }

    // ---- rendering ----

    private fun render() {
        val s = status()
        val shown = panels[step]
        panels.values.toSet().forEach { it.visibility = if (it === shown) View.VISIBLE else View.GONE }
        val (pos, total) = SetupFlow.position(step, s)
        tvStep.text = getString(R.string.setup_step_of, pos, total)
        progress.setProgressCompat(pos * 100 / total, true)
        tvTitle.setText(titleFor(step))
        tvWhy.setText(whyFor(step))

        when (step) {
            SetupStep.SERVER -> renderServer(s)
            SetupStep.BACKGROUND -> renderBackground(s)
            SetupStep.TEXTS -> renderTexts(s)
            SetupStep.WAKE_TEST -> { renderName(); renderWake(s) }
            SetupStep.DONE -> tvTries.text = getString(R.string.setup_done_tries, sm.getWakePhrase())
            SetupStep.WELCOME -> Unit
            else -> renderPermission(s)
        }

        btnBack.visibility = if (step == SetupStep.WELCOME) View.INVISIBLE else View.VISIBLE
        btnForward.setText(when {
            step == SetupStep.WELCOME -> R.string.setup_start
            step == SetupStep.DONE -> R.string.setup_finish
            SetupFlow.forwardIsSkip(step, s) -> R.string.setup_skip
            else -> R.string.setup_next
        })
        btnForward.isEnabled = !SetupFlow.blocked(step, s)
    }

    private fun renderServer(s: SetupStatus) {
        tvUrlPreview.text = getString(R.string.settings_url_preview, typedUrl().ifBlank { "not set" })
        val testing = serverJob?.isActive == true
        btnTest.isEnabled = s.serverAddressValid && !testing
        // A line about another address or token would mislead.
        tvServerResult.text = when {
            testing -> getString(R.string.setup_testing)
            resultKey == serverKey() -> resultLine
            else -> ""
        }
    }

    private fun renderName() {
        val (error, line) = AssistantNameUi.nameStatus(this, typedName(), sm.isWakeOnDevice())
        // A blank field keeps the current name: no error for it.
        layoutName.error = if (typedName().isBlank()) null else error
        tvNameStatus.text = line
    }

    private fun renderBackground(s: SetupStatus) {
        groupNotifications.visibility = if (s.notificationsApply) View.VISIBLE else View.GONE
        btnNotifications.isEnabled = !s.notificationsGranted
        tvNotifications.text = when {
            s.notificationsGranted -> getString(R.string.setup_allowed)
            "NOTIFICATIONS" in refused -> getString(R.string.setup_open_app_settings)
            else -> getString(R.string.setup_notifications_why)
        }
        btnBattery.isEnabled = !s.batteryExempt
        tvBattery.text = if (s.batteryExempt) getString(R.string.setup_battery_done) else getString(R.string.setup_not_allowed)
        val dnd = AppPermissions.dndAccess(this)   // optional: not part of isDone, so it never holds the step back
        btnDnd.isEnabled = !dnd
        tvDnd.text = if (dnd) getString(R.string.setup_dnd_done) else getString(R.string.setup_not_allowed)
    }

    private fun renderTexts(s: SetupStatus) {
        tvTextsRead.text = if (s.listenerAccess) getString(R.string.setup_allowed) else getString(R.string.setup_texts_read_summary)
        tvTextsSend.text = when {
            s.smsGranted -> getString(R.string.setup_allowed)
            "TEXTS_SMS" in refused -> getString(R.string.setup_open_app_settings)
            else -> getString(R.string.setup_texts_send_summary)
        }
        btnTextsSend.isEnabled = !s.smsGranted
    }

    private fun renderWake(s: SetupStatus) {
        val needsMic = SetupFlow.waitingOn(step, s) != null
        val running = wakeEngine != null
        btnWake.isEnabled = !running
        btnWake.setText(if (needsMic) R.string.setup_mic_allow else R.string.setup_wake_start)
        if (needsMic && !running) tvWakeResult.setText(R.string.setup_wake_needs_mic)
    }

    private fun renderPermission(s: SetupStatus) {
        val done = SetupFlow.isDone(step, s)
        val body = when (step) {
            SetupStep.ASSISTANT -> getString(R.string.setup_assistant_body, getString(R.string.app_name))
            else -> ""
        }
        tvPermBody.text = body
        tvPermBody.visibility = if (body.isEmpty() || done) View.GONE else View.VISIBLE
        btnPerm.setText(when (step) {
            SetupStep.MICROPHONE -> R.string.setup_mic_allow
            SetupStep.ASSISTANT -> R.string.setup_assistant_open
            else -> R.string.setup_next
        })
        btnPerm.isEnabled = !done
        tvPermStatus.text = when {
            done && step == SetupStep.ASSISTANT -> getString(R.string.setup_assistant_done, getString(R.string.app_name))
            done -> getString(R.string.setup_allowed)
            step.name in refused -> getString(R.string.setup_open_app_settings)
            else -> getString(R.string.setup_not_allowed)
        }
    }

    private fun titleFor(step: SetupStep): Int = when (step) {
        SetupStep.WELCOME -> R.string.setup_welcome_title
        SetupStep.SERVER -> R.string.setup_server_title
        SetupStep.MICROPHONE -> R.string.setup_mic_title
        SetupStep.BACKGROUND -> R.string.setup_background_title
        SetupStep.TEXTS -> R.string.setup_texts_title
        SetupStep.ASSISTANT -> R.string.setup_assistant_title
        SetupStep.WAKE_TEST -> R.string.setup_wake_title
        SetupStep.DONE -> R.string.setup_done_title
    }

    private fun whyFor(step: SetupStep): Int = when (step) {
        SetupStep.WELCOME -> R.string.setup_welcome_why
        SetupStep.SERVER -> R.string.setup_server_why
        SetupStep.MICROPHONE -> R.string.setup_mic_why
        SetupStep.BACKGROUND -> R.string.setup_background_why
        SetupStep.TEXTS -> R.string.setup_texts_why
        SetupStep.ASSISTANT -> R.string.setup_assistant_why
        SetupStep.WAKE_TEST -> R.string.setup_wake_why
        SetupStep.DONE -> R.string.setup_done_why
    }

    // ---- actions ----

    private fun onPermissionButton() {
        when (step) {
            SetupStep.MICROPHONE -> request(step.name, listOf(Manifest.permission.RECORD_AUDIO))
            SetupStep.ASSISTANT -> AppPermissions.openAssistantSettings(this)
            else -> Unit
        }
    }

    private fun request(key: String, permissions: List<String>) {
        val missing = AppPermissions.missing(this, permissions)
        if (missing.isEmpty() || key in refused) {
            AppPermissions.openAppDetails(this)
            return
        }
        askingFor = key
        askedPermissions = missing
        permissionLauncher.launch(missing.toTypedArray())
    }

    private fun testConnection() {
        // The "untested" dialog can offer Test connection while one is already running; a second
        // job would clear serverJob and drop "Testing" while the first still ran.
        if (serverJob?.isActive == true) return
        hideKeyboard()
        val url = typedUrl()
        val token = typedToken()
        val key = serverKey()
        // Started after the assignment: the main dispatcher runs the body at once, and render()
        // needs serverJob set to show "Testing".
        val job = lifecycleScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            val result = withContext(Dispatchers.IO) { HealthProbe.check(url, token) }
            // Never log the token; the address and the outcome are what a support log needs.
            AppLogger.i(TAG, "setup connection test $url: $result")
            // The fields may have changed while the test ran: the result belongs to what was tested.
            resultKey = key
            resultOk = result is HealthProbe.Result.Ok
            resultLine = HealthProbe.message(result, token.isNotBlank())
            serverJob = null
            render()
        }
        serverJob = job
        job.start()
        render()
    }

    /** The filter as the service will start it: On/Off as set, Auto from the current audio route (the same rule as Settings' test). */
    private fun wakeFilterOn(): Boolean = WakeFilterPolicy.resolve(app.wakelark.settings.DeviceStore.current(this, sm).filter, AudioRouteProbe.current(this))

    /** Settings' wake test, through the same WakeTest helper, with the saved name and phrase. */
    private fun startWakeTest() {
        // The test listens for the phrase built from the name above it, so a typed name is saved first.
        if (status().nameValid) saveName()
        if (!AppPermissions.granted(this, Manifest.permission.RECORD_AUDIO)) {
            request(SetupStep.MICROPHONE.name, listOf(Manifest.permission.RECORD_AUDIO))
            return
        }
        stopWakeTest()
        val phrase = sm.getWakePhrase()
        val seconds = (WakeTest.DURATION_MS / 1000).toInt()
        wakeHits = 0
        tvWakeTip.visibility = View.GONE
        tvWakeResult.text = getString(R.string.setup_wake_say, phrase, seconds)
        // Only a running service is paused: sending it an action would start it, and its own
        // wake listener would then compete with this one (the reason Settings pauses it).
        if (serviceRunning()) {
            sendToService(Intent(this, VoiceService::class.java).setAction(VoiceService.ACTION_PAUSE_MANUAL_MIC))
            pausedService = true
        }
        val engine = WakeTest.engine(this, sm.isWakeOnDevice(), phrase, sm.getAssistantName(), sm.getWakeWordSensitivity(),
            app.wakelark.settings.DeviceStore.current(this, sm).micGain, wakeFilterOn(), sm.getWakeWordModel()) { db -> runOnUiThread { meter.progress = WakeTest.meterLevel(db) } }
        wakeEngine = engine
        fun listen() {
            engine.startListening(
                onWakeWordDetected = {
                    runOnUiThread {
                        if (wakeEngine !== engine) return@runOnUiThread
                        wakeHits++
                        wakeHeard = true
                        tvWakeResult.text = getString(R.string.setup_wake_caught, wakeHits)
                        AppLogger.i(TAG, "setup wake test: caught $wakeHits")
                        render()
                        listen()
                    }
                },
                onError = { err ->
                    runOnUiThread {
                        if (wakeEngine !== engine) return@runOnUiThread
                        stopWakeTest()
                        tvWakeResult.text = getString(R.string.setup_wake_error, err)
                        tvWakeTip.visibility = View.VISIBLE
                        render()
                    }
                },
            )
        }
        listen()
        render()
        wakeJob = lifecycleScope.launch {
            delay(WakeTest.DURATION_MS)
            if (wakeEngine !== engine) return@launch
            val n = wakeHits
            stopWakeTest()
            tvWakeResult.text = if (n == 0) resources.getQuantityString(R.plurals.setup_wake_none, seconds, seconds) else resources.getQuantityString(R.plurals.setup_wake_result, n, n, seconds)
            tvWakeTip.visibility = if (n == 0) View.VISIBLE else View.GONE
            AppLogger.i(TAG, "setup wake test finished: caught $n in $seconds s (on-device ${sm.isWakeOnDevice()})")
            render()
        }
    }

    private fun stopWakeTest() {
        wakeJob?.cancel()
        wakeJob = null
        wakeEngine?.release()
        wakeEngine = null
        if (::meter.isInitialized) meter.progress = 0
        if (pausedService) {
            sendToService(Intent(this, VoiceService::class.java).setAction(VoiceService.ACTION_RESUME_MANUAL_MIC))
            pausedService = false
        }
    }

    // ---- service ----

    /** The app's own service only, which getRunningServices still reports on current Android. */
    @Suppress("DEPRECATION")
    private fun serviceRunning(): Boolean = try {
        (getSystemService(ACTIVITY_SERVICE) as ActivityManager).getRunningServices(Int.MAX_VALUE)
            .any { it.service.className == VoiceService::class.java.name }
    } catch (_: Exception) { false }

    private fun refreshService() {
        if (serviceRunning()) sendToService(Intent(this, VoiceService::class.java).setAction(VoiceService.ACTION_REFRESH_SETTINGS))
    }

    private fun sendToService(intent: Intent) {
        try { startService(intent) } catch (e: Exception) { AppLogger.w(TAG, "could not reach the voice service: ${e.message}") }
    }

    private fun hideKeyboard() {
        currentFocus?.let { (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(it.windowToken, 0) }
    }

    companion object {
        private const val TAG = "SetupActivity"
        private const val STATE_STEP = "setup_step"
        private const val STATE_TESTED = "setup_tested"
        private const val STATE_SERVER_LINE = "setup_server_line"
        private const val STATE_SERVER_OK = "setup_server_ok"
        private const val STATE_WAKE_HITS = "setup_wake_hits"
        private const val STATE_WAKE_HEARD = "setup_wake_heard"
        private const val STATE_WAKE_LINE = "setup_wake_line"
        private const val STATE_WAKE_TIP = "setup_wake_tip"
        private const val STATE_REFUSED = "setup_refused"
        private const val STATE_DENIALS = "setup_denials"
    }
}
