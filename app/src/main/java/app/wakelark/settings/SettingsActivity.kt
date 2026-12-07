package app.wakelark.settings

import okhttp3.*
import app.wakelark.api.AssistantApiClient
import android.media.MediaPlayer
import android.view.View
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.text.method.ScrollingMovementMethod
import android.content.Intent
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.AutoCompleteTextView
import android.widget.AdapterView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.lifecycle.lifecycleScope
import app.wakelark.R
import app.wakelark.api.ConnectionMonitor
import app.wakelark.service.VoiceService
import app.wakelark.tts.AndroidTtsEngine
import app.wakelark.util.AppLogger
import app.wakelark.util.DiagLevel
import app.wakelark.ui.ChatHistoryManager
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import androidx.core.widget.doAfterTextChanged
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

private const val STATE_PAGE = "settings_page"

/**
 * The Settings screen, all pages, in one activity. Pages are listed in [SettingsPage]. Each page's rows
 * are in its layout file. Each row's value is read and saved through [SettingsManager].
 *
 * Settings: a list of categories (SettingsPage), each a page in the same scroll view. The
 * toolbar arrow and system back go from a page to the list. There is no Save button: switches,
 * dropdowns and sliders apply as they change, and a typed field is written when it loses focus,
 * a page is left or the screen pauses ([commitFields]: only the fields that were edited). The
 * voice service hears about it through [SettingsManager.registerChangeListener].
 *
 * To add a setting (the one place per step):
 *   1. a key with getter and setter in SettingsManager;
 *   2. a row in that page's layout, res/layout/settings_page_<page>.xml (SwitchRow, SliderRow,
 *      or a text field);
 *   3. a switch: bind it with bind(id, getter, setter) in bindSimpleSwitchesAndLocation-style helpers, or a
 *      setOnCheckedChangeListener in [setupListeners]; a slider: load it in [loadSettings] and
 *      write it from its change listener (when fromUser); a field: load it in [loadSettings] and
 *      add it to [typedFields] and [commitFields];
 *   4. only if the list line should show it: [SettingsSummaries] and [summaryFor].
 * A new category is a [SettingsPage] entry, a settings_page_*.xml and an include in
 * activity_settings.xml.
 *
 * Order in this file:
 *   - the fields, then onCreate, which calls bindViews, setupDropdowns, loadSettings, setupListeners,
 *     the log loop, the connection monitor, initializeTtsVoices and setupPages in that order;
 *   - the list and its pages: setupPages, buildHub, showPage, refreshHub, summaryFor;
 *   - bindViews, setupDropdowns, loadSettings, setupListeners;
 *   - accent swatches, slider value labels, the URL preview;
 *   - Patience, Interrupting, cue style and the voice picker;
 *   - commitFields and commitAssistantName;
 *   - initializeTtsVoices, then the cue sound dropdowns and the speech substitution preview;
 *   - setupConnectionMonitor and the log loop;
 *   - clearing messages, onDestroy, onResume, the Privacy summary and the voice button test;
 *   - the bind helpers that setupListeners calls (speech prefs, switches and location, keep listening),
 *     and the read-aloud apps dialog;
 *   - commitEach, outside the class.
 */
class SettingsActivity : AppCompatActivity() {

    internal var settingsManager: SettingsManager? = null
    private var nav: SettingsNavigator? = null
    private var assistantApiClient: AssistantApiClient = AssistantApiClient()
    internal val logHandler = Handler(Looper.getMainLooper())
    private var isLogRunning = false
    // Anti-recreate-flood guards for the theme radio
    private var pendingRecreate = false
    private var lastRecreateAtMs = 0L

    private lateinit var inputServer: TextInputEditText
    private lateinit var inputToken: TextInputEditText
    internal lateinit var inputWakePhrase: TextInputEditText
    internal lateinit var inputAssistantName: TextInputEditText
    private lateinit var layoutAssistantName: com.google.android.material.textfield.TextInputLayout
    private lateinit var tvAssistantNameStatus: TextView
    private lateinit var inputWordFixes: TextInputEditText
    private lateinit var inputCalendarExclude: TextInputEditText
    private lateinit var inputPersonality: TextInputEditText
    private lateinit var inputAboutMe: TextInputEditText
    private lateinit var tvUrlPreview: TextView
    private lateinit var tvApiTimeoutValue: TextView
    private lateinit var sliderApiTimeout: SliderRow
    private lateinit var rowVoice: View
    private lateinit var tvVoiceSummary: TextView
    private lateinit var radioPatience: android.widget.RadioGroup
    private lateinit var radioInterrupt: android.widget.RadioGroup
    private lateinit var tvInterruptNeeds: TextView
    private lateinit var radioCueMode: android.widget.RadioGroup
    private lateinit var radioTheme: android.widget.RadioGroup
    private lateinit var rowCueSounds: View
    private lateinit var tvCueSoundsSummary: TextView
    private lateinit var layoutReminders: View
    private lateinit var rowVoiceButtonState: View
    private lateinit var tvVoiceButtonState: TextView
    /** True while code sets a radio group, so its listener does not run as if the user had. */
    private var settingRadios = false
    private lateinit var dropdownTtsSubstitutionMode: MaterialAutoCompleteTextView
    private lateinit var tvPreviewBefore: TextView
    private lateinit var tvPreviewAfter: TextView
    private lateinit var switchMarkdown: MaterialSwitch

    internal lateinit var btnTestTts: MaterialButton
    private lateinit var tvTtsRateValue: TextView
    internal lateinit var sliderTtsRate: Slider
    private lateinit var tvTtsPitchValue: TextView
    internal lateinit var sliderTtsPitch: Slider
    internal lateinit var btnTestMic: MaterialButton
    internal lateinit var tvSttResult: TextView
    internal lateinit var btnTestSttRecognition: MaterialButton
    internal lateinit var tvSttDiagResult: TextView
    internal lateinit var sliderSensitivity: Slider
    internal lateinit var btnTestWw: MaterialButton
    private lateinit var btnCalibrateWake: MaterialButton
    internal lateinit var tvWwResult: TextView
    internal lateinit var levelMeter: SeekBar
    private lateinit var tvSilenceValue: TextView
    private lateinit var sliderSilence: Slider
    private lateinit var tvSendWaitValue: TextView
    private lateinit var sliderSendWait: Slider
    private lateinit var tvCountdownValue: TextView
    private lateinit var sliderCountdown: Slider
    /** Mic gain of the device in force now (Devices page); the wake test and its meter use it. */
    internal var deviceMicGain = 1.5f
    private lateinit var tvCueVolumeValue: TextView
    private lateinit var sliderCueVolume: Slider

    internal lateinit var tvDiagServer: TextView
    private lateinit var tvDiagVersion: TextView
    private lateinit var tvDiagTts: TextView
    internal lateinit var btnTestApi: MaterialButton
    internal lateinit var switchWakeOnDevice: MaterialSwitch
    private lateinit var switchVoiceButton: MaterialSwitch
    private lateinit var tvVoiceButtonRoutes: TextView
    private lateinit var tvVoiceButtonStatus: TextView
    private lateinit var tvAnswerPauseValue: TextView
    private lateinit var sliderAnswerPause: SliderRow
    private val buttonTestHandler = Handler(Looper.getMainLooper())
    private var buttonTestPoll: Runnable? = null
    private lateinit var switchWakeClips: MaterialSwitch
    private lateinit var switchDiagUpload: MaterialSwitch
    private lateinit var radioShareMessages: android.widget.RadioGroup
    internal lateinit var tvLogBuffer: TextView
    private lateinit var btnCopyLogs: MaterialButton
    private lateinit var btnExportLogs: MaterialButton
    private lateinit var btnClearLogs: MaterialButton
    private lateinit var toolbar: com.google.android.material.appbar.MaterialToolbar
    private lateinit var scroll: android.widget.ScrollView
    private var permissions: PermissionsSection? = null
    private var currentPage: SettingsPage? = null
    private val hubRows = mutableMapOf<SettingsPage, View>()
    private val backToList = object : androidx.activity.OnBackPressedCallback(false) {
        override fun handleOnBackPressed() { showPage(currentPage?.parent) }
    }
    internal lateinit var micMeter: SeekBar
    internal lateinit var tvTtsResult: TextView
    private lateinit var radioWriteMode: android.widget.RadioGroup
    private lateinit var radioReminderDelivery: android.widget.RadioGroup
    private lateinit var tvWriteUndoSummary: TextView
    private lateinit var rowVoiceButton: SwitchRow
    private lateinit var rowApiTimeout: SliderRow
    private lateinit var rowTtsRate: SliderRow
    private lateinit var rowTtsPitch: SliderRow
    private lateinit var rowReplyLength: SliderRow
    private lateinit var rowSilence: SliderRow
    private lateinit var rowSendWait: SliderRow
    private lateinit var rowAnswerPause: SliderRow
    private lateinit var rowCountdown: SliderRow
    private lateinit var rowCueVolume: SliderRow
    private lateinit var rowSensitivity: SliderRow
    /** The typed fields, in the order [commitFields] writes them (the wake phrase before the name that rewrites it). */
    private val typedFields by lazy { listOf(inputServer, inputToken, inputWakePhrase, inputAssistantName, inputWordFixes, inputCalendarExclude, inputPersonality, inputAboutMe) }
    /** Fields the user has typed in since they were last written. */
    private val edited = mutableSetOf<TextInputEditText>()

    // Accent color swatches
    private lateinit var swatchOrange: View
    private lateinit var swatchBlue: View
    private lateinit var swatchGreen: View
    private lateinit var swatchPurple: View
    private lateinit var swatchRed: View
    private lateinit var swatchTeal: View
    private lateinit var dropdownLogLevel: AutoCompleteTextView

    private lateinit var connectionMonitor: ConnectionMonitor
    internal var settingsTts: TextToSpeech? = null
    internal var availableVoices: List<Voice> = emptyList()
    private var voicesByLanguage: Map<String, List<Voice>> = emptyMap()
    private val diagnostics = SettingsDiagnostics(this)
    private var settingsTtsRequestedEngine: String? = null
    internal var lastTtsTestStatus: String = "Not tested"

    // Sound cue dropdowns
    private lateinit var dropdownWakeSound: MaterialAutoCompleteTextView
    private lateinit var dropdownTickSound: MaterialAutoCompleteTextView
    private lateinit var dropdownEndSound: MaterialAutoCompleteTextView
    private lateinit var dropdownSttAcceptedSound: MaterialAutoCompleteTextView
    // Maps display label (e.g. "ack_tone") → raw resource ID; playSoundPreview plays it with MediaPlayer
    private val soundIdMap: Map<String, Int> = CueSounds.allChoices.associateWith { app.wakelark.audio.CueRes.id(it) }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Init SettingsManager off the main thread, but wait up to 5 s for it (this still blocks onCreate).
        // EncryptedSharedPreferences does crypto and file I/O on the calling thread; the timeout keeps a
        // stuck keystore from hanging the input dispatcher. On timeout settingsManager stays null and the
        // try below finishes the screen.
        val latch = CountDownLatch(1)
        Thread {
            try {
                settingsManager = SettingsManager.getInstance(this)
            } catch (e: Throwable) {
                AppLogger.e("SettingsActivity", "SettingsManager init error", e)
            } finally {
                latch.countDown()
            }
        }.start()
        latch.await(5, TimeUnit.SECONDS)

        // Apply theme using loaded preference (after init, before super.onCreate).
        AppCompatDelegate.setDefaultNightMode(
            try { settingsManager?.nightMode() ?: AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM } catch (e: Exception) { AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM }
        )
        super.onCreate(savedInstanceState)

        try {
            setContentView(R.layout.activity_settings)
            app.wakelark.ui.AssistantNameUi.apply(findViewById(android.R.id.content))

            bindViews()
            setupDropdowns()
            applyLogTextColor()
            loadSettings()
            setupListeners()
            startLogUpdateLoop()
            setupConnectionMonitor()
            initializeTtsVoices()
            setupPages(savedInstanceState)
            markHeadings(findViewById(android.R.id.content))
            RadioDescriptions.attachAll(findViewById(R.id.settings_scroll))
            nav = SettingsNavigator(this, findViewById(R.id.page_hub), scroll, ::showPage).also {
                it.install()
                if (savedInstanceState == null) it.openFromIntent(intent)
            }
            navDrawer.install()
            androidx.core.content.ContextCompat.registerReceiver(this, settingChanged,
                android.content.IntentFilter(SettingsNavigator.ACTION_SETTING_CHANGED), androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        } catch (e: Throwable) {
            AppLogger.e("SettingsActivity", "Crash during init", e)
            writeCrashLog("init", "phase-total", e)
            Toast.makeText(this, "Settings error: ${e.message}", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    // -- the list and its pages -----------------------------------------------------------------

    private fun setupPages(savedInstanceState: Bundle?) {
        // The drawer's menu button, as on every screen (v67). Back still leaves a page for the list, then Settings.
        toolbar.setNavigationOnClickListener { navDrawer.open() }
        onBackPressedDispatcher.addCallback(this, backToList)
        permissions = PermissionsSection(this, onChanged = { refreshHub() }, onLocationAsked = {
            // The service adds the location type to itself on its next start intent, while the app is on screen.
            sendToVoiceService(app.wakelark.service.VoiceService.ACTION_REFRESH_SETTINGS)
        }).also { it.build(findViewById(R.id.perm_list), findViewById(R.id.perm_summary_icon), findViewById(R.id.perm_summary_text)) }
        buildHub()
        showPage(SettingsPage.fromName(savedInstanceState?.getString(STATE_PAGE)))
    }

    private fun buildHub() {
        val list = findViewById<LinearLayout>(R.id.page_hub)
        list.removeAllViews()
        hubRows.clear()
        var lastGroup = -1
        for (page in SettingsPage.entries.filter { it.onList }) {
            if (lastGroup != -1 && page.group != lastGroup) {
                list.addView(com.google.android.material.divider.MaterialDivider(this).apply {
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp(8); bottomMargin = dp(8)
                    }
                })
            }
            lastGroup = page.group
            val row = layoutInflater.inflate(R.layout.view_nav_row, list, false)
            row.findViewById<android.widget.ImageView>(R.id.nav_icon).setImageResource(page.icon)
            row.findViewById<TextView>(R.id.nav_title).setText(page.title)
            row.setOnClickListener { open(page) }
            list.addView(row)
            hubRows[page] = row
        }
        refreshHub()
    }

    private fun open(page: SettingsPage) {
        if (page == SettingsPage.PHONE_COMMANDS) startActivity(Intent(this, PhoneCommandsActivity::class.java))
        else showPage(page)
    }

    /** Shows [page], or the list when null. Leaving a page writes the fields typed on it. */
    private fun showPage(page: SettingsPage?) {
        if (currentPage != null && page != currentPage) commitFields()
        currentPage = page
        findViewById<View>(R.id.page_hub).visibility = if (page == null) View.VISIBLE else View.GONE
        for (p in SettingsPage.entries) {
            if (p.layoutId != 0) findViewById<View>(p.layoutId)?.visibility = if (p == page) View.VISIBLE else View.GONE
        }
        toolbar.title = getString(page?.title ?: R.string.settings)
        backToList.isEnabled = page != null
        scroll.scrollTo(0, 0)
        if (page == null) refreshHub()
        if (page == SettingsPage.PERMISSIONS) permissions?.refresh()
        if (page == SettingsPage.SPEECH) updateCueSoundsRow()
        if (page == SettingsPage.DIAGNOSTICS) showLogBuffer()
        hideKeyboard()
    }

    private fun hideKeyboard() {
        val imm = getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        currentFocus?.let { imm.hideSoftInputFromWindow(it.windowToken, 0); it.clearFocus() }
    }

    /** One line of current value under each list row. */
    private fun refreshHub() {
        val sm = settingsManager ?: return
        for ((page, row) in hubRows) {
            val summary = try { summaryFor(page, sm) } catch (e: Exception) { "" }
            val view = row.findViewById<TextView>(R.id.nav_summary)
            view.text = summary
            val incomplete = page == SettingsPage.PERMISSIONS && permissions?.counts()?.let { it.first < it.second } == true
            view.setTextColor(if (incomplete) androidx.core.content.ContextCompat.getColor(this, R.color.settings_warning_text) else resolveAttrColor(android.R.attr.textColorSecondary))
            row.contentDescription = "${getString(page.title)}. $summary"
        }
    }

    private fun summaryFor(page: SettingsPage, sm: SettingsManager): String = when (page) {
        SettingsPage.PERMISSIONS -> permissions?.summary().orEmpty()
        SettingsPage.ASSISTANT -> SettingsSummaries.assistant(sm.getAssistantName(), sm.getServerAddress(), sm.getReminderDelivery())
        SettingsPage.WAKE -> SettingsSummaries.wake(sm.getWakePhrase(), sm.isWakeOnDevice())
        SettingsPage.LISTENING -> SettingsSummaries.listening(sm.getPatience(), sm.getInterruptChoice())
        SettingsPage.SPEECH -> SettingsSummaries.speech(sm.getCueMode(), sm.getTtsSpeechRate(), sm.getTtsVoiceName().isNotBlank())
        SettingsPage.MESSAGES -> SettingsSummaries.messages(sm.isReadMessagesAloud())
        SettingsPage.PHONE_COMMANDS -> {
            val total = app.wakelark.commands.PhoneCommand.entries.count { it.switchable }
            SettingsSummaries.phoneCommands(total - sm.getCommandsOff().count { it.switchable }, total, sm.getWatchRemarks().word)
        }
        SettingsPage.PRIVACY -> SettingsSummaries.privacy(sm.getMessageSharing(), sm.getLocationMode(), sm.isWakeClips() || sm.isDiagUpload())
        SettingsPage.CONFIRMATIONS -> SettingsSummaries.confirmations(sm.getWriteMode() == WriteMode.UNDO, sm.isSendWithoutYes())
        SettingsPage.APPEARANCE -> SettingsSummaries.appearance(sm.getThemeMode(), sm.getUserAccentColor())
        SettingsPage.DIAGNOSTICS -> SettingsSummaries.diagnostics(DiagLevel.fromStored(sm.getLogLevel()).label, app.wakelark.stt.RecognizerName.current(this))
        SettingsPage.ABOUT -> SettingsSummaries.about(app.wakelark.BuildConfig.VERSION_NAME)
        SettingsPage.CUE_SOUNDS -> ""
    }

    private fun resolveAttrColor(attr: Int): Int = MaterialColors.getColor(this, attr, 0)

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    /** Group headings are headings for TalkBack's "next heading" navigation (the attribute needs API 28). */
    private fun markHeadings(root: View) {
        if (root.tag == "heading") androidx.core.view.ViewCompat.setAccessibilityHeading(root, true)
        if (root is android.view.ViewGroup) for (i in 0 until root.childCount) markHeadings(root.getChildAt(i))
    }

    /**
     * A setting changed by voice while this screen is open (v65): this screen reopens at the setting, highlighted,
     * showing the new value. Only fields typed in here are written on pause, so the change is not overwritten.
     */
    private val settingChanged = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, i: Intent) {
            val key = i.getStringExtra(SettingsNavigator.EXTRA_SETTING) ?: return
            // A fresh instance (no SINGLE_TOP: this one is finishing), so every row binds the new value.
            startActivity(Intent(this@SettingsActivity, SettingsActivity::class.java).putExtra(SettingsNavigator.EXTRA_SETTING, key))
            finish()
            @Suppress("DEPRECATION") overridePendingTransition(0, 0)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        nav?.openFromIntent(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_PAGE, currentPage?.name)
    }

    private val navDrawer by lazy { app.wakelark.ui.NavDrawer(this, R.id.nav_settings) }

    override fun onPause() {
        super.onPause()
        commitFields()
    }

    /**
     * Looks up every view this screen keeps in a field. Runs once in onCreate, before loadSettings and
     * setupListeners, which use these fields. A SliderRow gives its slider and value text; a SwitchRow
     * gives its switch. It also makes accessibility services read the API token as dots, and opens the
     * log level dropdown on tap.
     */
    private fun bindViews() {
        toolbar = findViewById(R.id.settings_toolbar)
        scroll = findViewById(R.id.settings_scroll)
        micMeter = findViewById(R.id.audio_level_meter_mic)
        tvTtsResult = findViewById(R.id.tv_tts_test_result)
        radioWriteMode = findViewById(R.id.radio_write_mode)
        radioReminderDelivery = findViewById(R.id.radio_reminder_delivery)
        tvWriteUndoSummary = findViewById(R.id.tv_write_undo_summary)
        rowApiTimeout = findViewById(R.id.row_api_timeout)
        rowTtsRate = findViewById(R.id.row_tts_rate)
        rowTtsPitch = findViewById(R.id.row_tts_pitch)
        rowReplyLength = findViewById(R.id.row_reply_length)
        rowSilence = findViewById(R.id.row_silence)
        rowSendWait = findViewById(R.id.row_send_wait)
        rowAnswerPause = findViewById(R.id.row_answer_pause)
        rowCountdown = findViewById(R.id.row_countdown)
        rowCueVolume = findViewById(R.id.row_cue_volume)
        rowSensitivity = findViewById(R.id.row_ww_sensitivity)
        rowVoiceButton = findViewById(R.id.switch_voice_button)
        inputServer = findViewById(R.id.input_server_address)
        inputToken = findViewById(R.id.input_api_token)
        // Accessibility services read a field's text even when it shows dots; give them dots too (the field stays editable).
        androidx.core.view.ViewCompat.setAccessibilityDelegate(inputToken, object : androidx.core.view.AccessibilityDelegateCompat() {
            override fun onInitializeAccessibilityNodeInfo(host: android.view.View, info: androidx.core.view.accessibility.AccessibilityNodeInfoCompat) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.text = TokenMask.forAccessibility(inputToken.text)
            }
        })
        inputWakePhrase = findViewById(R.id.input_wake_phrase)
        inputAssistantName = findViewById(R.id.input_assistant_name)
        layoutAssistantName = findViewById(R.id.layout_assistant_name)
        tvAssistantNameStatus = findViewById<TextView>(R.id.tv_assistant_name_status).also { app.wakelark.ui.AssistantNameUi.keep(it) }
        inputWordFixes = findViewById(R.id.input_word_fixes)
        inputCalendarExclude = findViewById(R.id.input_calendar_exclude)
        inputPersonality = findViewById(R.id.input_assistant_personality)
        inputAboutMe = findViewById(R.id.input_about_me)
        tvUrlPreview = findViewById(R.id.tv_url_preview)
        tvApiTimeoutValue = rowApiTimeout.valueView
        sliderApiTimeout = rowApiTimeout.apply { useStops(DurationStops.API_TIMEOUT_S) { getString(R.string.label_api_timeout_value, it.toInt()) } }
        rowVoice = findViewById(R.id.row_voice)
        tvVoiceSummary = findViewById(R.id.tv_voice_summary)
        radioPatience = findViewById(R.id.radio_patience)
        radioInterrupt = findViewById(R.id.radio_interrupt)
        tvInterruptNeeds = findViewById(R.id.tv_interrupt_needs)
        radioCueMode = findViewById(R.id.radio_cue_mode)
        radioTheme = findViewById(R.id.radio_theme)
        rowCueSounds = findViewById(R.id.row_cue_sounds)
        tvCueSoundsSummary = findViewById(R.id.tv_cue_sounds_summary)
        layoutReminders = findViewById(R.id.layout_reminders)
        rowVoiceButtonState = findViewById(R.id.row_voice_button_state)
        tvVoiceButtonState = findViewById(R.id.tv_voice_button_state)
        dropdownTtsSubstitutionMode = findViewById(R.id.dropdown_tts_substitution_mode)
        tvPreviewBefore = findViewById(R.id.tv_preview_before)
        tvPreviewAfter = findViewById(R.id.tv_preview_after)
        dropdownWakeSound = findViewById(R.id.dropdown_wake_sound)
        dropdownTickSound = findViewById(R.id.dropdown_tick_sound)
        dropdownEndSound = findViewById(R.id.dropdown_end_sound)
        dropdownSttAcceptedSound = findViewById(R.id.dropdown_stt_accepted_sound)
        switchMarkdown = findViewById<SwitchRow>(R.id.switch_markdown_enabled).switch

        btnTestTts = findViewById(R.id.btn_test_tts)
        tvTtsRateValue = rowTtsRate.valueView
        sliderTtsRate = rowTtsRate.slider
        tvTtsPitchValue = rowTtsPitch.valueView
        sliderTtsPitch = rowTtsPitch.slider
        btnTestMic = findViewById(R.id.btn_test_mic)
        tvSttResult = findViewById(R.id.tv_stt_test_result)
        btnTestSttRecognition = findViewById(R.id.btn_test_stt_recognition)
        tvSttDiagResult = findViewById(R.id.tv_stt_diag_result)
        sliderSensitivity = rowSensitivity.slider
        btnTestWw = findViewById(R.id.btn_test_ww)
        btnCalibrateWake = findViewById(R.id.btn_calibrate_wake)
        tvWwResult = findViewById(R.id.tv_ww_test_result)
        levelMeter = findViewById(R.id.audio_level_meter)
        tvSilenceValue = rowSilence.valueView
        sliderSilence = rowSilence.slider
        tvSendWaitValue = rowSendWait.valueView
        sliderSendWait = rowSendWait.slider
        tvCountdownValue = rowCountdown.valueView
        sliderCountdown = rowCountdown.slider
        tvCueVolumeValue = rowCueVolume.valueView
        sliderCueVolume = rowCueVolume.slider

        tvDiagServer = findViewById(R.id.tv_diag_server)
        tvDiagVersion = findViewById(R.id.tv_diag_version)
        tvDiagTts = findViewById(R.id.tv_diag_tts)
        btnTestApi = findViewById(R.id.btn_test_api)
        switchWakeOnDevice = findViewById<SwitchRow>(R.id.switch_wake_on_device).switch
        switchVoiceButton = rowVoiceButton.switch
        tvVoiceButtonRoutes = rowVoiceButton.summaryView
        tvVoiceButtonStatus = findViewById(R.id.tv_voice_button_status)
        tvAnswerPauseValue = rowAnswerPause.valueView
        sliderAnswerPause = rowAnswerPause.apply { useStops(DurationStops.ANSWER_PAUSE_S) { getString(R.string.label_answer_pause_value, it) } }
        switchWakeClips = findViewById<SwitchRow>(R.id.switch_wake_clips).switch
        switchDiagUpload = findViewById<SwitchRow>(R.id.switch_diag_upload).switch
        radioShareMessages = findViewById(R.id.radio_share_messages)
        tvLogBuffer = findViewById(R.id.tv_log_buffer)
        btnCopyLogs = findViewById(R.id.btn_copy_logs)
        btnExportLogs = findViewById(R.id.btn_export_logs)
        btnClearLogs = findViewById(R.id.btn_clear_logs)
        swatchOrange = findViewById(R.id.swatch_orange)
        swatchBlue = findViewById(R.id.swatch_blue)
        swatchGreen = findViewById(R.id.swatch_green)
        swatchPurple = findViewById(R.id.swatch_purple)
        swatchRed = findViewById(R.id.swatch_red)
        swatchTeal = findViewById(R.id.swatch_teal)
        dropdownLogLevel = findViewById<AutoCompleteTextView>(R.id.dropdown_log_level)
        dropdownLogLevel.setOnClickListener { dropdownLogLevel.showDropDown() }
    }

    private fun setupDropdowns() {
        dropdownTtsSubstitutionMode.setOnClickListener { dropdownTtsSubstitutionMode.showDropDown() }
        dropdownTtsSubstitutionMode.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) dropdownTtsSubstitutionMode.showDropDown()
        }
        // Sound cue dropdowns: click/focus shows dropdown; selection plays preview + saves
        listOf(dropdownWakeSound, dropdownTickSound, dropdownEndSound, dropdownSttAcceptedSound).forEach { dropdown ->
            dropdown.setOnClickListener { dropdown.showDropDown() }
            dropdown.setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) dropdown.showDropDown()
            }
        }
    }

    /** Log text in the theme's primary text color. */
    private fun applyLogTextColor() {
        tvLogBuffer.setTextColor(resolveAttrColor(android.R.attr.textColorPrimary))
    }

    private fun setupLogLevelDropdown() {
        val labels = DiagLevel.entries.map { it.label }
        dropdownLogLevel.setAdapter(ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, labels))
        dropdownLogLevel.setText(DiagLevel.fromStored(settingsManager!!.getLogLevel()).label, false)
    }

    private fun loadSettings() {
        inputServer.setText(settingsManager!!.getServerAddress())
        inputToken.setText(settingsManager!!.getApiToken())
        inputWakePhrase.setText(settingsManager!!.getWakePhrase())
        inputAssistantName.setText(settingsManager!!.getAssistantName())
        inputWordFixes.setText(settingsManager!!.getWordFixes())
        inputCalendarExclude.setText(settingsManager!!.getCalendarExclude())
        inputPersonality.setText(settingsManager!!.getAssistantPersonality())
        inputAboutMe.setText(settingsManager!!.getAboutMe())

        sliderApiTimeout.value = settingsManager!!.getApiTimeout().toFloat()
        // TTS voice and language are set in initializeTtsVoices() once voices are loaded

        switchMarkdown.isChecked = settingsManager!!.isMarkdownEnabled()
        settingRadios = true
        radioTheme.check(when (settingsManager!!.getThemeMode()) {
            ThemeMode.SYSTEM -> R.id.radio_theme_system
            ThemeMode.LIGHT -> R.id.radio_theme_light
            ThemeMode.DARK -> R.id.radio_theme_dark
        })
        settingRadios = false
        setupLogLevelDropdown()
        updateSwatchSelection(settingsManager!!.getUserAccentColor())

        sliderTtsRate.value = settingsManager!!.getTtsSpeechRate()
        sliderTtsPitch.value = settingsManager!!.getTtsPitch()
        rowReplyLength.slider.value = ReplyLength.indexOf(settingsManager!!.getReplyLength()).toFloat()
        sliderSensitivity.value = settingsManager!!.getWakeWordSensitivity()
        // Migrate silence timeout to new 5-step grid (5–30 sec) if needed
        val rawSilence = settingsManager!!.getSilenceTimeout()
        val migratedSilence = if (rawSilence < 5) 5 else ((rawSilence + 2) / 5) * 5  // round to nearest 5
        sliderSilence.value = migratedSilence.coerceIn(5, 30).toFloat()
        sliderSendWait.value = ((settingsManager!!.getSendWaitMs() / 500L) * 0.5f).coerceIn(0.5f, 5.0f)
        sliderCountdown.value = (settingsManager!!.getCountdownMs() / 1000L).toFloat().coerceIn(3f, 10f)
        sliderAnswerPause.value = settingsManager!!.getAnswerPauseMs() / 1000f
        if (migratedSilence != rawSilence) {
            settingsManager!!.setSilenceTimeout(migratedSilence)
        }

        deviceMicGain = DeviceStore.current(this, settingsManager!!).micGain
        sliderCueVolume.value = (settingsManager!!.getCueVolume() * 100f).toInt()
            .coerceIn(0, 100).toFloat()

        updateVoiceValueLabels()
        updateWriteUndoSummary()
        updateUrlPreview()
        loadSoundDropdowns()

        switchWakeOnDevice.isChecked = settingsManager!!.isWakeOnDevice()
        settingRadios = true
        radioInterrupt.check(interruptRadio(settingsManager!!.getInterruptChoice()))
        radioCueMode.check(when (settingsManager!!.getCueMode()) {
            CueMode.TONES -> R.id.radio_cue_tones
            CueMode.SPOKEN -> R.id.radio_cue_spoken
            CueMode.OFF -> R.id.radio_cue_off
        })
        settingRadios = false
        setupPatienceTexts()
        refreshPatienceChoice()
        updateInterruptEnabled()
        updateCueSoundsRow()
        updateVoiceSummary()
        updateRemindersVisibility()
        switchVoiceButton.isChecked = settingsManager!!.isVoiceButton()
        switchWakeClips.isChecked = settingsManager!!.isWakeClips()
        switchDiagUpload.isChecked = settingsManager!!.isDiagUpload()
        radioShareMessages.check(MessageSharingChange.radioFor(settingsManager!!.getMessageSharing()))
        radioWriteMode.check(if (settingsManager!!.getWriteMode() == WriteMode.UNDO) R.id.radio_write_undo else R.id.radio_write_confirm)
        radioReminderDelivery.check(if (settingsManager!!.getReminderDelivery() == app.wakelark.timers.ReminderDelivery.SERVER) R.id.radio_reminder_server else R.id.radio_reminder_phone)
    }

    /**
     * Attaches what each control does when the user changes it. Runs after loadSettings, so the values set
     * while loading are not saved again. Radio groups also skip changes made in code (settingRadios), and
     * sliders save only when the change came from the user.
     * Switches, radios, dropdowns and sliders save at once through SettingsManager. Typed fields are only
     * marked as edited here; commitFields writes them when the field loses focus.
     * It also connects the test buttons to SettingsDiagnostics, folds the Advanced groups, and calls the
     * bind helpers for the remaining rows.
     */
    private fun setupListeners() {
        val sm = settingsManager!!
        val listener = object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { updateUrlPreview() }
            override fun afterTextChanged(s: android.text.Editable?) {}
        }
        inputServer.addTextChangedListener(listener)
        switchMarkdown.setOnCheckedChangeListener { _, on -> settingsManager!!.setMarkdownEnabled(on) }
        // A typed field is written when it loses focus (or the page is left, or the screen pauses), not on every key.
        for (f in typedFields) {
            f.doAfterTextChanged { if (f.hasFocus()) edited += f }
            f.setOnFocusChangeListener { _, focused -> if (!focused) commitFields() }
        }
        switchWakeOnDevice.setOnCheckedChangeListener { _, on -> settingsManager!!.setWakeOnDevice(on); updateAssistantNameStatus(); updateInterruptEnabled() }
        inputAssistantName.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: android.text.Editable?) = updateAssistantNameStatus()
        })
        updateAssistantNameStatus()
        radioInterrupt.setOnCheckedChangeListener { _, id ->
            if (settingRadios) return@setOnCheckedChangeListener
            settingsManager!!.setInterruptChoice(interruptFor(id))
        }
        radioCueMode.setOnCheckedChangeListener { _, id ->
            if (settingRadios) return@setOnCheckedChangeListener
            settingsManager!!.setCueMode(when (id) {
                R.id.radio_cue_spoken -> CueMode.SPOKEN
                R.id.radio_cue_off -> CueMode.OFF
                else -> CueMode.TONES
            })
            updateCueSoundsRow()
        }
        radioPatience.setOnCheckedChangeListener { _, id ->
            if (settingRadios) return@setOnCheckedChangeListener
            val p = when (id) {
                R.id.radio_patience_quick -> Patience.QUICK
                R.id.radio_patience_normal -> Patience.NORMAL
                R.id.radio_patience_relaxed -> Patience.RELAXED
                else -> return@setOnCheckedChangeListener
            }
            applyPatience(p)
        }
        rowCueSounds.setOnClickListener { if (settingsManager!!.getCueMode() == CueMode.TONES) showPage(SettingsPage.CUE_SOUNDS) }
        rowVoice.setOnClickListener { showVoicePicker() }
        findViewById<View>(R.id.row_devices)?.setOnClickListener { startActivity(Intent(this, DevicesActivity::class.java)) }
        rowVoiceButtonState.setOnClickListener {
            if (app.wakelark.button.VoiceButton.isAssistant(this)) startButtonTest() else openAssistantSettings()
        }
        switchVoiceButton.setOnCheckedChangeListener { _, on -> settingsManager!!.setVoiceButton(on); refreshVoiceButtonRoutes() }
        sliderAnswerPause.onChange { v, user -> updateVoiceValueLabels(); refreshPatienceChoice(); if (user) sm.setAnswerPauseMs(sliderMs(v)) }
        findViewById<MaterialButton>(R.id.btn_assistant_app)?.setOnClickListener { openAssistantSettings() }
        switchWakeClips.setOnCheckedChangeListener { _, on ->
            settingsManager!!.setWakeClips(on)
            app.wakelark.diag.WakeClips.enabled = on
        }
        switchDiagUpload.setOnCheckedChangeListener { _, on ->
            settingsManager!!.setDiagUpload(on)
            app.wakelark.diag.DiagUploader.enabled = on
        }
        // Read on every message and every turn (InboxUploader, LocalInbox), so it takes effect at once, no Save.
        radioShareMessages.setOnCheckedChangeListener { _, id -> MessageSharingChange.apply(this, settingsManager!!, MessageSharingChange.fromRadio(id)) }
        findViewById<MaterialButton>(R.id.btn_clear_messages)?.setOnClickListener { confirmClearMessages() }

        btnTestTts.setOnClickListener { diagnostics.testTts() }
        btnTestMic.setOnClickListener { diagnostics.testMic() }
        btnTestSttRecognition.setOnClickListener { diagnostics.testSttRecognition() }
        btnTestWw.setOnClickListener { diagnostics.testWakeWord() }
        btnCalibrateWake.setOnClickListener { sendToVoiceService(app.wakelark.service.VoiceService.ACTION_CALIBRATE_WAKE) }
        btnTestApi.setOnClickListener { diagnostics.probeApi() }

        btnCopyLogs.setOnClickListener { diagnostics.copyLogs() }
        btnExportLogs.setOnClickListener { diagnostics.exportLogsToFile() }
        findViewById<MaterialButton>(R.id.btn_quick_start)?.setOnClickListener {
            startActivity(Intent(this, app.wakelark.ui.HelpActivity::class.java))
        }
        // Write typed edits first: setup reads the saved values.
        findViewById<MaterialButton>(R.id.btn_run_setup)?.setOnClickListener {
            commitFields()
            startActivity(Intent(this, app.wakelark.setup.SetupActivity::class.java))
            finish()
        }
        btnClearLogs.setOnClickListener { diagnostics.clearLogs() }
        radioTheme.setOnCheckedChangeListener { _, id ->
            if (settingRadios) return@setOnCheckedChangeListener
            settingsManager!!.setThemeMode(when (id) {
                R.id.radio_theme_light -> ThemeMode.LIGHT
                R.id.radio_theme_dark -> ThemeMode.DARK
                else -> ThemeMode.SYSTEM
            })
            AppCompatDelegate.setDefaultNightMode(settingsManager!!.nightMode())
            // Flood guard: ignore if a recreate was triggered in the last 2 seconds.
            val now = System.currentTimeMillis()
            if (!pendingRecreate && (now - lastRecreateAtMs) > 2_000) {
                pendingRecreate = true
                lastRecreateAtMs = now
                // Defer to next message-loop tick. Calling recreate() synchronously
                // inside a listener during mid-lifecycle transition can timeout
                // the input dispatcher under monkey stress.
                window.decorView.post { recreate() }
            }
        }

        setupAccentColorPicker()

        dropdownLogLevel.setOnItemClickListener { _: android.widget.AdapterView<*>, _: View, position: Int, _: Long ->
            val level = DiagLevel.entries.getOrElse(position) { DiagLevel.VERBOSE }
            settingsManager!!.setLogLevel(level.level)
            AppLogger.logLevel = level.level
            AppLogger.i("SettingsActivity", "Log detail set to: ${level.label}")
        }
        radioReminderDelivery.setOnCheckedChangeListener { _, id ->
            settingsManager!!.setReminderDelivery(if (id == R.id.radio_reminder_server) app.wakelark.timers.ReminderDelivery.SERVER else app.wakelark.timers.ReminderDelivery.PHONE)
        }
        radioWriteMode.setOnCheckedChangeListener { _, id ->
            settingsManager!!.setWriteMode(if (id == R.id.radio_write_undo) WriteMode.UNDO else WriteMode.CONFIRM)
            updateWriteUndoSummary()
        }

        // A slider is written as the user moves it (the sm.set... calls below); loading and the Patience presets set it in code.
        sliderApiTimeout.onChange { v, user -> updateVoiceValueLabels(); if (user) sm.setApiTimeout(v.toInt()) }
        sliderTtsRate.addOnChangeListener { _, v, user -> updateVoiceValueLabels(); if (user) sm.setTtsSpeechRate(v) }
        sliderTtsPitch.addOnChangeListener { _, v, user -> updateVoiceValueLabels(); if (user) sm.setTtsPitch(v) }
        rowReplyLength.slider.addOnChangeListener { _, v, user -> updateVoiceValueLabels(); if (user) sm.setReplyLength(ReplyLength.fromIndex(v.toInt())) }
        sliderSensitivity.addOnChangeListener { _, value, fromUser ->
            updateVoiceValueLabels()
            if (fromUser) {
                settingsManager!!.setWakeWordSensitivity(value)
            }
        }
        sliderSilence.addOnChangeListener { _, v, user -> updateVoiceValueLabels(); refreshPatienceChoice(); if (user) sm.setSilenceTimeout(v.toInt()) }
        sliderSendWait.addOnChangeListener { _, v, user -> updateVoiceValueLabels(); refreshPatienceChoice(); if (user) sm.setSendWaitMs(sliderMs(v)) }
        sliderCountdown.addOnChangeListener { _, v, user -> updateVoiceValueLabels(); updateWriteUndoSummary(); if (user) sm.setCountdownMs(sliderMs(v)) }
        sliderCueVolume.addOnChangeListener { _, v, user -> updateVoiceValueLabels(); if (user) sm.setCueVolume(v / 100f) }

        bindAdvanced(R.id.adv_wake_header, R.id.adv_wake_body, R.id.adv_wake_arrow)
        bindAdvanced(R.id.adv_listening_header, R.id.adv_listening_body, R.id.adv_listening_arrow)
        bindAdvanced(R.id.adv_speech_header, R.id.adv_speech_body, R.id.adv_speech_arrow)
        bindAdvanced(R.id.adv_assistant_header, R.id.adv_assistant_body, R.id.adv_assistant_arrow)
        // Custom timing: show the sliders it consists of.
        if (settingsManager!!.getPatience() == null) findViewById<View>(R.id.adv_listening_header).performClick()

        // TTS Substitution Mode: populate dropdown + live preview on selection change
        setupTtsSubstitutionModeDropdown()
        bindSpeechPrefs()
        bindSimpleSwitchesAndLocation()
        bindKeepListening()
    }

    /** An "Advanced" group: folded until its header is tapped, so the page leads with what most people change. */
    private fun bindAdvanced(headerId: Int, bodyId: Int, arrowId: Int) {
        val header = findViewById<View>(headerId)
        val body = findViewById<View>(bodyId)
        val arrow = findViewById<android.widget.ImageView>(arrowId)
        body.visibility = View.GONE
        arrow.rotation = -90f
        androidx.core.view.ViewCompat.setStateDescription(header, getString(R.string.collapse))
        header.setOnClickListener {
            val open = body.visibility != View.VISIBLE
            body.visibility = if (open) View.VISIBLE else View.GONE
            arrow.animate().rotation(if (open) 0f else -90f).setDuration(150).start()
            androidx.core.view.ViewCompat.setStateDescription(header, getString(if (open) R.string.expand else R.string.collapse))
        }
    }

    /** Set up click listeners for each color swatch. */
    private fun setupAccentColorPicker() {
        val swatches = listOf(
            swatchOrange to SettingsManager.ACCENT_COLOR_PRESETS[0],
            swatchBlue to SettingsManager.ACCENT_COLOR_PRESETS[1],
            swatchGreen to SettingsManager.ACCENT_COLOR_PRESETS[2],
            swatchPurple to SettingsManager.ACCENT_COLOR_PRESETS[3],
            swatchRed to SettingsManager.ACCENT_COLOR_PRESETS[4],
            swatchTeal to SettingsManager.ACCENT_COLOR_PRESETS[5]
        )
        for ((swatch, hex) in swatches) {
            swatch.setOnClickListener {
                settingsManager!!.setUserAccentColor(hex)
                updateSwatchSelection(hex)
                window.decorView.post {
                    window.decorView.postDelayed({ recreate() }, 50)
                }
            }
        }
    }

    /**
     * Apply selection indication to the swatch matching `selectedHex`.
     * Selected swatch gets a white ring (elevation ring); others are flat.
     */
    private fun updateSwatchSelection(selectedHex: String) {
        val swatches = listOf(
            swatchOrange to SettingsManager.ACCENT_COLOR_PRESETS[0],
            swatchBlue to SettingsManager.ACCENT_COLOR_PRESETS[1],
            swatchGreen to SettingsManager.ACCENT_COLOR_PRESETS[2],
            swatchPurple to SettingsManager.ACCENT_COLOR_PRESETS[3],
            swatchRed to SettingsManager.ACCENT_COLOR_PRESETS[4],
            swatchTeal to SettingsManager.ACCENT_COLOR_PRESETS[5]
        )
        for ((swatch, hex) in swatches) {
            val isSelected = hex.equals(selectedHex, ignoreCase = true)
            // Use a ring drawable for selection: a circle with a white stroke
            val ringDrawable = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(android.graphics.Color.parseColor(hex))
                setStroke(if (isSelected) 4 else 2, android.graphics.Color.WHITE)
                setSize(36 * resources.displayMetrics.density.toInt(), 36 * resources.displayMetrics.density.toInt())
            }
            swatch.background = ringDrawable
            swatch.elevation = if (isSelected) 8f else 0f
        }
    }

    private fun updateVoiceValueLabels() {
        rowApiTimeout.setValueText(getString(R.string.label_api_timeout_value, sliderApiTimeout.value.toInt()))
        rowTtsRate.setValueText(getString(R.string.label_tts_speed_value, sliderTtsRate.value))
        rowTtsPitch.setValueText(getString(R.string.label_tts_pitch_value, sliderTtsPitch.value))
        ReplyLength.fromIndex(rowReplyLength.slider.value.toInt()).let { rowReplyLength.setValueText(getString(R.string.label_reply_length_value, it.label, it.spoken)) }
        rowSilence.setValueText(app.wakelark.ui.AssistantNameUi.named(this, R.string.label_silence_timeout_value, sliderSilence.value.toInt()))
        rowSendWait.setValueText(getString(R.string.label_send_wait_value, sliderSendWait.value))
        rowCountdown.setValueText(getString(R.string.label_countdown_value, sliderCountdown.value))
        rowAnswerPause.setValueText(getString(R.string.label_answer_pause_value, sliderAnswerPause.value))
        rowCueVolume.setValueText(getString(R.string.label_cue_volume, sliderCueVolume.value.toInt()))
        rowSensitivity.setValueText(String.format(Locale.US, "%.2f", sliderSensitivity.value))
    }

    /** Under "Save at once": the time is the Cancel window, so it follows that slider. */
    private fun updateWriteUndoSummary() {
        tvWriteUndoSummary.text = getString(R.string.write_mode_undo_summary, sliderCountdown.value.toInt())
    }

    /** Under the name field: whether the name is valid and which listener its wake phrase will use (AssistantNameUi.nameStatus). */
    private fun updateAssistantNameStatus() {
        val (error, status) = app.wakelark.ui.AssistantNameUi.nameStatus(this, inputAssistantName.text?.toString().orEmpty(), switchWakeOnDevice.isChecked)
        layoutAssistantName.error = error
        tvAssistantNameStatus.text = status
    }

    private fun updateUrlPreview() {
        val url = SettingsManager.resolveBaseUrl(inputServer.text.toString(), "")
        tvUrlPreview.text = getString(R.string.settings_url_preview, url.ifBlank { "not set" })
        updateRemindersVisibility()
    }

    /** Reminder delivery is a server-operator choice: shown only once a server address is typed. */
    private fun updateRemindersVisibility() {
        layoutReminders.visibility = if (inputServer.text.isNullOrBlank()) View.GONE else View.VISIBLE
    }

    // -- Patience, Interrupting, cue style, voice ---------------------------------------------

    private var patienceNoteTexts: Map<Int, TextView> = emptyMap()

    /** The Patience radios carry the real numbers of each preset (Patience.numbers). */
    private fun setupPatienceTexts() {
        val rows = listOf(
            Triple(R.id.radio_patience_quick, R.id.tv_patience_quick, Patience.QUICK),
            Triple(R.id.radio_patience_normal, R.id.tv_patience_normal, Patience.NORMAL),
            Triple(R.id.radio_patience_relaxed, R.id.tv_patience_relaxed, Patience.RELAXED),
        )
        for ((radio, note, p) in rows) {
            findViewById<android.widget.RadioButton>(radio).text = p.label
            findViewById<TextView>(note).text = p.numbers
        }
    }

    private fun sliderMs(v: Float): Long = Math.round(v * 1000f).toLong()

    /** Sets the three timing sliders and keys to a preset. */
    private fun applyPatience(p: Patience) {
        settingsManager!!.setPatience(p)
        sliderSilence.value = p.replyWindowSeconds.toFloat()
        sliderSendWait.value = p.sendWaitMs / 1000f
        sliderAnswerPause.value = p.answerPauseMs / 1000f
        updateVoiceValueLabels()
        refreshPatienceChoice()
    }

    /** Selects the preset the sliders match, or Custom (shown only then) with its numbers. */
    private fun refreshPatienceChoice() {
        if (!::radioPatience.isInitialized) return
        val p = Patience.fromValues(sliderSilence.value.toInt(), sliderMs(sliderSendWait.value), sliderMs(sliderAnswerPause.value))
        val custom = findViewById<android.widget.RadioButton>(R.id.radio_patience_custom)
        val customNote = findViewById<TextView>(R.id.tv_patience_custom)
        custom.visibility = if (p == null) View.VISIBLE else View.GONE
        customNote.visibility = if (p == null) View.VISIBLE else View.GONE
        customNote.text = Patience.numbers(sliderMs(sliderAnswerPause.value), Patience.NORMAL.quickCommandWaitMs,
            sliderMs(sliderSendWait.value), sliderSilence.value.toInt())
        settingRadios = true
        radioPatience.check(when (p) {
            Patience.QUICK -> R.id.radio_patience_quick
            Patience.NORMAL -> R.id.radio_patience_normal
            Patience.RELAXED -> R.id.radio_patience_relaxed
            null -> R.id.radio_patience_custom
        })
        settingRadios = false
    }

    private fun interruptRadio(m: InterruptMode): Int = when (m) {
        InterruptMode.AUTO -> R.id.radio_interrupt_auto
        InterruptMode.TALK -> R.id.radio_interrupt_talk
        InterruptMode.WAKE -> R.id.radio_interrupt_wake
        InterruptMode.OFF -> R.id.radio_interrupt_off
    }

    private fun interruptFor(id: Int): InterruptMode = when (id) {
        R.id.radio_interrupt_talk -> InterruptMode.TALK
        R.id.radio_interrupt_wake -> InterruptMode.WAKE
        R.id.radio_interrupt_off -> InterruptMode.OFF
        else -> InterruptMode.AUTO
    }

    /** Both ways to interrupt need the on-device wake listener: without it the choice is disabled and says why. */
    private fun updateInterruptEnabled() {
        val on = InterruptMode.enabled(switchWakeOnDevice.isChecked)
        for (i in 0 until radioInterrupt.childCount) radioInterrupt.getChildAt(i).isEnabled = on
        tvInterruptNeeds.visibility = if (on) View.GONE else View.VISIBLE
    }

    /** The "Choose cue sounds" row works only while the cue style is Tones. */
    private fun updateCueSoundsRow() {
        if (!::rowCueSounds.isInitialized) return
        val sm = settingsManager ?: return
        val mode = sm.getCueMode()
        val tones = mode == CueMode.TONES
        val cues = mode != CueMode.OFF
        rowCueSounds.isEnabled = tones
        rowCueSounds.alpha = if (tones) 1f else 0.5f
        tvCueSoundsSummary.text = getString(if (tones) R.string.cue_sounds_row_summary else R.string.cue_sounds_row_off)
        rowCueVolume.isEnabled = cues
        rowCueVolume.alpha = if (cues) 1f else 0.5f
        rowCueVolume.slider.isEnabled = cues
    }

    /** "System default", with the voice it resolves to once the voices are loaded. */
    private fun defaultVoiceLabel(): String = VoiceChoice.defaultLabel(getString(R.string.label_system_default),
        try { settingsTts?.voices?.let { AndroidTtsEngine.bestDefault(it)?.name } } catch (_: Exception) { null })

    private fun updateVoiceSummary() {
        val sm = settingsManager ?: return
        tvVoiceSummary.text = VoiceChoice.summary(defaultVoiceLabel(), sm.getTtsLanguage(), sm.getTtsVoiceName())
    }

    /** One picker for language and voice: the phone default, then each language's voices under its heading. */
    private fun showVoicePicker() {
        val names = voicesByLanguage.mapValues { (_, voices) -> voices.map { AndroidTtsEngine.displayVoiceName(it) } }
        val entries = VoiceChoice.entries(defaultVoiceLabel(), names)
        val checked = VoiceChoice.selectedIndex(entries, settingsManager!!.getTtsVoiceName())
        val adapter = object : ArrayAdapter<String>(this, android.R.layout.simple_list_item_single_choice, entries.map { it.label }) {
            override fun isEnabled(position: Int) = !entries[position].heading
            override fun getView(position: Int, convertView: View?, parent: android.view.ViewGroup): View {
                val v = super.getView(position, convertView, parent) as android.widget.CheckedTextView
                val heading = entries[position].heading
                v.checkMarkDrawable = if (heading) null else v.checkMarkDrawable
                v.typeface = if (heading) android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL) else android.graphics.Typeface.DEFAULT
                v.setTextColor(if (heading) resolveAttrColor(androidx.appcompat.R.attr.colorPrimary) else resolveAttrColor(android.R.attr.textColorPrimary))
                return v
            }
        }
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(R.string.voice_picker_title)
            .setSingleChoiceItems(adapter, checked) { dialog, which ->
                val e = entries[which]
                settingsManager!!.setTtsLanguage(e.language)
                settingsManager!!.setTtsVoiceName(e.voiceName)
                updateVoiceSummary()
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /**
     * Writes the typed fields the user edited, and no others: a field nobody touched is not written back over a
     * value changed elsewhere (by voice, by setup). The voice service hears of each change through the settings listener.
     */
    private fun commitFields() {
        val sm = settingsManager ?: return
        if (edited.isEmpty()) return
        commitEach(edited, typedFields) { f ->
            when (f) {
                inputServer -> sm.setServerAddress(f.text.toString())
                inputToken -> {
                    sm.setApiToken(f.text.toString().trim())
                    app.wakelark.diag.DiagUploader.token = sm.getApiToken()
                    app.wakelark.diag.WakeClips.token = sm.getApiToken()
                }
                inputWakePhrase -> sm.setWakePhrase(f.text?.toString().orEmpty())
                inputAssistantName -> commitAssistantName(sm)
                inputWordFixes -> sm.setWordFixes(f.text?.toString().orEmpty())
                inputCalendarExclude -> sm.setCalendarExclude(f.text?.toString().orEmpty())
                inputPersonality -> sm.setAssistantPersonality(f.text?.toString().orEmpty())
                inputAboutMe -> sm.setAboutMe(f.text?.toString().orEmpty())
            }
        }
    }

    private fun commitAssistantName(sm: SettingsManager) {
        val typedName = inputAssistantName.text?.toString().orEmpty()
        if (AssistantName.clean(typedName) == sm.getAssistantName()) return
        if (sm.setAssistantName(typedName)) {
            inputWakePhrase.setText(sm.getWakePhrase())
            app.wakelark.ui.AssistantNameUi.apply(findViewById(android.R.id.content))
            updateAssistantNameStatus()
            AppLogger.i("SettingsActivity", "Assistant name changed (wake phrase now on-device: ${
                app.wakelark.wakeword.KwsWakeWordEngine.supports(this, sm.getWakePhrase())})")
        } else {
            inputAssistantName.setText(sm.getAssistantName())
            Toast.makeText(this, app.wakelark.ui.AssistantNameUi.nameError(this, typedName), Toast.LENGTH_LONG).show()
        }
    }

    internal fun sendToVoiceService(action: String) {
        try {
            startService(Intent(this, app.wakelark.service.VoiceService::class.java).apply { this.action = action })
        } catch (e: Exception) {
            AppLogger.e("SettingsActivity", "Failed to send $action to VoiceService", e)
        }
    }

    /**
     * Starts this screen's own TextToSpeech, on the engine the app prefers or else the phone default.
     * Any earlier instance is shut down first. When the engine is ready, it lists the voices that work
     * offline, groups them by language for the voice picker, and updates the voice summary. Its progress
     * listener reports the voice test on the Diagnostics page and turns the test button back on.
     * If the engine fails to start, the Diagnostics status says so and the picker has no voices.
     */
    private fun initializeTtsVoices() {
        settingsTts?.shutdown()
        settingsTtsRequestedEngine = AndroidTtsEngine.preferredEnginePackage(this)
        val onInit = TextToSpeech.OnInitListener { status ->
            if (status != TextToSpeech.SUCCESS) {
                AppLogger.e("SettingsActivity", "Failed to initialize TTS voices: $status")
                lastTtsTestStatus = "Init failed ($status)"
                refreshTtsDiagnostics()
                return@OnInitListener
            }

            settingsTts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    runOnUiThread {
                        AppLogger.i("SettingsActivity", "Settings TTS utterance started: $utteranceId")
                        lastTtsTestStatus = "Speaking"
                        tvTtsResult.text = "Voice: speaking..."
                        refreshTtsDiagnostics()
                    }
                }

                override fun onDone(utteranceId: String?) {
                    runOnUiThread {
                        AppLogger.i("SettingsActivity", "Settings TTS utterance complete: $utteranceId")
                        lastTtsTestStatus = "Completed"
                        tvTtsResult.text = "Voice: complete"
                        btnTestTts.isEnabled = true
                        refreshTtsDiagnostics()
                    }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    runOnUiThread {
                        AppLogger.e("SettingsActivity", "Settings TTS utterance error: $utteranceId")
                        lastTtsTestStatus = "Error"
                        tvTtsResult.text = "Voice: error"
                        btnTestTts.isEnabled = true
                        refreshTtsDiagnostics()
                    }
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    runOnUiThread {
                        AppLogger.e("SettingsActivity", "Settings TTS utterance error: $utteranceId code=$errorCode")
                        lastTtsTestStatus = "Error code $errorCode"
                        tvTtsResult.text = "Voice error: $errorCode"
                        btnTestTts.isEnabled = true
                        refreshTtsDiagnostics()
                    }
                }
            })

            availableVoices = settingsTts?.voices
                ?.filter { !it.isNetworkConnectionRequired }
                ?.sortedWith(compareBy({ it.locale.displayName }, { it.name }))
                ?.toList()
                ?: emptyList()

            // Group voices by language+country display string
            val languageGroups = availableVoices.groupBy { voice ->
                buildString {
                    append(voice.locale.displayLanguage)
                    val country = voice.locale.displayCountry
                    if (country.isNotBlank()) {
                        append(" (")
                        append(country)
                        append(")")
                    }
                }
            }
            voicesByLanguage = languageGroups

            updateVoiceSummary()

            lastTtsTestStatus = "Ready"
            AppLogger.i(
                "SettingsActivity",
                "Settings TTS ready: requested=${AndroidTtsEngine.engineLabel(this, settingsTtsRequestedEngine)} default=${settingsTts?.defaultEngine}"
            )
            refreshTtsDiagnostics()
        }
        settingsTts = if (settingsTtsRequestedEngine != null) {
            TextToSpeech(this, onInit, settingsTtsRequestedEngine)
        } else {
            TextToSpeech(this, onInit)
        }
    }

    internal fun refreshTtsDiagnostics() {
        val requested = AndroidTtsEngine.engineLabel(this, settingsTtsRequestedEngine)
        val defaultEngine = settingsTts?.defaultEngine
        val active = AndroidTtsEngine.engineLabel(this, defaultEngine)
        tvDiagTts.text = "Voice engine: requested=$requested | default=$active | status=$lastTtsTestStatus"
    }

    // -------------------------------------------------------------------------
    // Sound cue helpers
    // -------------------------------------------------------------------------

    /** Populate each sound dropdown with its available options and restore saved selection. */
    private fun loadSoundDropdowns() {
        // Getters resolve a retired choice to the role default before the dropdown shows it,
        // so a retired choice is not shown as "none".
        populateSoundDropdown(dropdownWakeSound, CueRole.WAKE.options,
            settingsManager?.getPickedSound(CueRole.WAKE) ?: CueRole.WAKE.default)
        populateSoundDropdown(dropdownTickSound, CueRole.TICK.options,
            settingsManager?.getPickedSound(CueRole.TICK) ?: CueRole.TICK.default)
        populateSoundDropdown(dropdownEndSound, CueRole.END.options,
            settingsManager?.getPickedSound(CueRole.END) ?: CueRole.END.default)
        populateSoundDropdown(dropdownSttAcceptedSound, CueRole.STT_ACCEPTED.options,
            settingsManager?.getPickedSound(CueRole.STT_ACCEPTED) ?: CueRole.STT_ACCEPTED.default)

        // Register selection listeners AFTER populateSoundDropdown (which resets the adapter).
        // Must re-attach on every call since setAdapter() wipes prior listeners.
        val listenerMap = listOf(
            dropdownWakeSound to { label: String -> settingsManager?.setWakeSound(label) },
            dropdownTickSound to { label: String -> settingsManager?.setTickSound(label) },
            dropdownEndSound  to { label: String -> settingsManager?.setEndSound(label) },
            dropdownSttAcceptedSound to { label: String -> settingsManager?.setSttAcceptedSound(label) }
        )
        for ((dropdown, saver) in listenerMap) {
            dropdown.setOnItemClickListener { _: AdapterView<*>, _: View, _: Int, _: Long ->
                val label = dropdown.text?.toString() ?: return@setOnItemClickListener
                saver(label)
                playSoundPreview(label)
            }
        }
    }

    private fun populateSoundDropdown(dropdown: MaterialAutoCompleteTextView, options: List<String>, saved: String) {
        val adapter = ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, options)
        dropdown.setAdapter(adapter)
        dropdown.setText(saved.takeIf { it in options } ?: options.firstOrNull() ?: "", false)
    }

    /** Play a sound preview for the given display label. Silently skips unknown/placeholder IDs. */
    private fun playSoundPreview(label: String) {
        if (label == "none") return
        val resId = soundIdMap[label] ?: return
        if (resId == 0) return
        val vol = sliderCueVolume.value / 100f
        try {
            val player = MediaPlayer.create(this, resId)
            if (player == null) {
                AppLogger.e("SettingsActivity", "MediaPlayer.create returned null for $label")
                return
            }
            player.setVolume(vol, vol)
            player.setOnCompletionListener { it.release() }
            player.setOnErrorListener { it, _, _ -> it.release(); true }
            player.start()
            AppLogger.i("SettingsActivity", "Played sound preview: $label at vol=$vol")
        } catch (e: Exception) {
            AppLogger.e("SettingsActivity", "Sound preview failed for $label", e)
        }
    }

    /**
     * Set up the TTS substitution mode dropdown with 3 options:
     * None, Custom Rules, SpeechMarkdown.
     * Selection change triggers live preview update.
     */
    private fun setupTtsSubstitutionModeDropdown() {
        val labels = listOf(
            getString(R.string.tts_mode_none),      // "None"
            getString(R.string.tts_mode_custom),     // "Custom Rules"
            getString(R.string.tts_mode_speechmarkdown) // "SpeechMarkdown"
        )
        val adapter = ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, labels)
        dropdownTtsSubstitutionMode.setAdapter(adapter)

        // Restore saved value
        val savedMode = settingsManager!!.getTtsSubstitutionMode()
            .coerceIn(0, app.wakelark.settings.SettingsManager.TTS_MODE_SPEECH_MARKDOWN)
        dropdownTtsSubstitutionMode.setText(labels.getOrElse(savedMode) { labels[0] }, false)

        // Live preview update on selection change
        dropdownTtsSubstitutionMode.setOnItemClickListener { _: android.widget.AdapterView<*>, _: View, position: Int, _: Long ->
            settingsManager!!.setTtsSubstitutionMode(position)
            updateTtsPreview()
        }

        // Initial preview
        updateTtsPreview()
    }

    /**
     * Hardcoded sample text showcasing all supported SpeechMarkdown features.
     * Used in the live preview panel to demonstrate each mode's output.
     */
    private fun getTtsPreviewSampleText(): String {
        return ("## Document Title\n\n" +
            "This is **bold** text and this is `inline code with a period.`.\n\n" +
            "Use [label](https://example.com) or try x --> y and x <-- y.\n\n" +
            "Parameters: {key: value}, array[0], cost = $50 + tax%, x[i], and #hashtags.\n\n" +
            "| Column A | Column B |\n" +
            "|----------|----------|\n" +
            "| Value 1  | Value 2  |\n\n" +
            "Dinner is at 6:44 PM on 10/29, about 2.5 miles away, 72°F, \$5.")
    }

    /**
     * Update the live preview panel showing before (raw) and after (transformed) text
     * for the currently selected TTS substitution mode.
     */
    private fun updateTtsPreview() {
        val sampleText = getTtsPreviewSampleText()
        val mode = settingsManager!!.getTtsSubstitutionMode()
            .coerceIn(0, app.wakelark.settings.SettingsManager.TTS_MODE_SPEECH_MARKDOWN)

        val afterText = when (mode) {
            app.wakelark.settings.SettingsManager.TTS_MODE_NONE -> sampleText
            app.wakelark.settings.SettingsManager.TTS_MODE_CUSTOM_RULES -> {
                AndroidTtsEngine.sanitizeForTts(sampleText, settingsManager!!.is24Hour())
            }
            app.wakelark.settings.SettingsManager.TTS_MODE_SPEECH_MARKDOWN -> {
                app.wakelark.tts.SpeechMarkdownConverter.convert(sampleText)
            }
            else -> sampleText
        }

        tvPreviewBefore.text = sampleText
        tvPreviewAfter.text = afterText
    }

    private fun setupConnectionMonitor() {
        // Show version info immediately
        val pkgInfo = packageManager.getPackageInfo(packageName, 0)
        val versionName = pkgInfo.versionName ?: "?"
        val buildTime = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
            .format(Date(pkgInfo.lastUpdateTime))
        tvDiagVersion.text = "v${versionName} ($buildTime)"
        refreshTtsDiagnostics()

        // Initialize ConnectionMonitor and observe real state via StateFlow
        connectionMonitor = ConnectionMonitor(this)
        connectionMonitor.start()

        lifecycleScope.launch {
            connectionMonitor.state.collectLatest { state ->
                when (state) {
                    is ConnectionMonitor.ConnectionState.Connected -> {
                        tvDiagServer.text = "Server: connected (${state.responseTimeMs} ms), ${settingsManager!!.getServerUrl()}"
                    }
                    is ConnectionMonitor.ConnectionState.Connecting -> {
                        tvDiagServer.text = "Server: connecting…"
                    }
                    is ConnectionMonitor.ConnectionState.Error -> {
                        tvDiagServer.text = "Server: error, ${state.msg}"
                    }
                    is ConnectionMonitor.ConnectionState.Unknown -> {
                        tvDiagServer.text = "Server: unknown"
                    }
                }
            }
        }
    }

    private fun startLogUpdateLoop() {
        isLogRunning = true
        tvLogBuffer.movementMethod = ScrollingMovementMethod()
        tvLogBuffer.setTextIsSelectable(true)
        val updateTask = object : Runnable {
            override fun run() {
                if (!isLogRunning) return
                // Only the visible Diagnostics page is redrawn, and only when the log grew: the text can be many KB.
                if (currentPage == SettingsPage.DIAGNOSTICS && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) showLogBuffer()
                logHandler.postDelayed(this, 2000)
            }
        }
        logHandler.post(updateTask)
    }

    private var shownLog: String? = null

    private fun showLogBuffer() {
        val log = AppLogger.getLogBuffer().ifEmpty { "[No logs available]" }
        if (log == shownLog && tvLogBuffer.text.isNotEmpty()) return
        shownLog = log
        tvLogBuffer.text = log
    }

    /**
     * 2026-10-28 23:25: message content on the phone must be clearable on its own, apart
     * from "New session". A dialog is fine here: this is a Settings tap, not a voice turn.
     */
    private fun confirmClearMessages() {
        val sm = settingsManager!!
        val server = app.wakelark.texts.InboxReport.clearOnServer(sm.isShareMessages(), sm.wasShareMessages())
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(R.string.dialog_clear_messages_title)
            .setMessage(if (server) R.string.dialog_clear_messages_body_server else R.string.dialog_clear_messages_body)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.btn_clear) { _, _ -> clearMessages(server) }
            .show()
    }

    private fun clearMessages(server: Boolean) {
        val lines = ChatHistoryManager(this).clearTexts()
        app.wakelark.texts.MessageListener.Hub.clearMessages()
        app.wakelark.texts.LocalInbox.clear(this)
        if (!server) {
            Toast.makeText(this, "Cleared $lines message lines from this phone", Toast.LENGTH_SHORT).show()
            return
        }
        app.wakelark.texts.InboxUploader.clear(this) { ok ->
            runOnUiThread {
                if (ok && !settingsManager!!.isShareMessages()) settingsManager!!.forgetSharedMessages()
                Toast.makeText(this,
                    if (ok) "Cleared on this phone and on the server"
                    else "Cleared on this phone. The server could not be reached; try again later.",
                    Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun writeCrashLog(phase: String, step: String, t: Throwable) {
        try {
            val logFile = File(filesDir, "settings_crash.log")
            val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
            logFile.appendText("[$timestamp] PHASE:$phase STEP:$step ERROR:${t.message}\n${t.stackTraceToString()}\n\n")
        } catch (e: Exception) { }
    }

    override fun onDestroy() {
        super.onDestroy()
        try { unregisterReceiver(settingChanged) } catch (_: IllegalArgumentException) { }
        buttonTestPoll?.let { buttonTestHandler.removeCallbacks(it) }
        app.wakelark.button.VoiceButton.stopTest()
        isLogRunning = false
        logHandler.removeCallbacksAndMessages(null)
        diagnostics.release()
        settingsTts?.shutdown()
        settingsTts = null
        if (::connectionMonitor.isInitialized) {
            connectionMonitor.shutdown()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshLocationMode()
        permissions?.refresh()
        refreshVoiceButtonRoutes()
        refreshPrivacySummary()
        // The permission can be taken away in system settings while the switch stays on.
        settingsManager?.let { sm -> if (sm.isShareContacts() && !contactsGranted()) { sm.setShareContacts(false); findViewById<SwitchRow>(R.id.switch_share_contacts)?.isChecked = false } }
    }

    private fun contactsGranted() = checkSelfPermission(android.Manifest.permission.READ_CONTACTS) == android.content.pm.PackageManager.PERMISSION_GRANTED

    // Turning "Contacts" on needs the permission; the answer decides whether the switch stays on.
    private val contactsPermission = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { granted ->
        val sm = settingsManager ?: return@registerForActivityResult
        sm.setShareContacts(granted)
        if (!granted) {
            findViewById<SwitchRow>(R.id.switch_share_contacts)?.isChecked = false
            Toast.makeText(this, R.string.share_contacts_denied, Toast.LENGTH_LONG).show()
        }
        refreshPrivacySummary()
    }

    /** The top line of Privacy: what the assistant can see and run now, as three labelled lines. */
    private fun refreshPrivacySummary() {
        val sm = settingsManager ?: return
        val view = findViewById<TextView>(R.id.tv_privacy_summary) ?: return
        val (seen, hidden) = SettingsSummaries.privacyAccess(sm.isTellPhoneActions(), sm.isShareAlarmsTimers(), sm.isShareSettings(), sm.isShareContacts(), sm.getMessageSharing())
        fun names(l: List<SettingsSummaries.Access>): String {
            val words = l.map { getString(when (it) {
                SettingsSummaries.Access.ACTIONS -> R.string.privacy_group_actions
                SettingsSummaries.Access.ALARMS_TIMERS -> R.string.privacy_group_alarms
                SettingsSummaries.Access.SETTINGS -> R.string.privacy_group_settings
                SettingsSummaries.Access.ALERTS -> R.string.privacy_group_alerts
                SettingsSummaries.Access.CONTACTS -> R.string.privacy_group_contacts
                SettingsSummaries.Access.MESSAGES -> R.string.privacy_group_messages
            }) }
            return if (android.os.Build.VERSION.SDK_INT >= 29) android.icu.text.ListFormatter.getInstance().format(words) else words.joinToString(", ")
        }
        val total = app.wakelark.commands.PhoneCommand.entries.count { it.switchable }
        val off = sm.getCommandsOff().count { it.switchable }
        val commands = when {
            off == 0 -> getString(R.string.privacy_summary_commands_on)
            off >= total -> getString(R.string.privacy_summary_commands_off_all)
            else -> resources.getQuantityString(R.plurals.privacy_summary_commands_off, off, off)
        }
        view.text = listOfNotNull(getString(R.string.privacy_summary_see, names(seen)), hidden.takeIf { it.isNotEmpty() }?.let { getString(R.string.privacy_summary_not, names(it)) }, commands).joinToString("\n")
    }

    private fun refreshVoiceButtonRoutes() {
        val vb = app.wakelark.button.VoiceButton
        tvVoiceButtonState.text = SettingsSummaries.voiceButton(vb.isAssistant(this), settingsManager?.isVoiceButton() ?: true)
        val voiceCmd = vb.defaultFor(this, Intent.ACTION_VOICE_COMMAND)
        val target = if (voiceCmd == packageName) AssistantName.current else vb.label(this, voiceCmd)
        tvVoiceButtonRoutes.text = getString(R.string.voice_button_routes,
            app.wakelark.ui.AssistantNameUi.named(this, if (vb.isAssistant(this)) R.string.voice_button_is_assistant else R.string.voice_button_not_assistant), target)
    }

    /** Digital assistant app setting: Android does not let an app make itself the assistant. */
    private fun openAssistantSettings() = app.wakelark.setup.AppPermissions.openAssistantSettings(this)

    /**
     * "Test the button": for 10 s a press is shown here instead of starting the assistant. Reports
     * what arrived, or the setup step that is missing, and logs the outcome for the phone log.
     */
    private fun startButtonTest() {
        val vb = app.wakelark.button.VoiceButton
        buttonTestPoll?.let { buttonTestHandler.removeCallbacks(it) }
        val before = vb.last?.atMs ?: 0L
        val started = android.os.SystemClock.elapsedRealtime()
        vb.startTest()
        tvVoiceButtonStatus.visibility = View.VISIBLE
        tvVoiceButtonStatus.text = getString(R.string.voice_button_test_waiting)
        val poll = object : Runnable {
            override fun run() {
                val e = vb.last
                if (e != null && e.atMs > before) {
                    val at = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date(e.wallMs))
                    tvVoiceButtonStatus.text = app.wakelark.ui.AssistantNameUi.named(this@SettingsActivity, if (settingsManager!!.isVoiceButton()) R.string.voice_button_test_ok else R.string.voice_button_test_ok_off, e.action, at)
                    AppLogger.i("SettingsActivity", "button test: received ${e.action} from ${e.from}")
                    refreshVoiceButtonRoutes()
                    return
                }
                if (android.os.SystemClock.elapsedRealtime() - started >= vb.TEST_MS) {
                    vb.stopTest()
                    val assistant = vb.isAssistant(this@SettingsActivity)
                    tvVoiceButtonStatus.text = if (assistant) app.wakelark.ui.AssistantNameUi.named(this@SettingsActivity, R.string.voice_button_test_no_event)
                        else app.wakelark.ui.AssistantNameUi.named(this@SettingsActivity, R.string.voice_button_test_not_assistant, vb.label(this@SettingsActivity, vb.defaultFor(this@SettingsActivity, Intent.ACTION_ASSIST)), getString(R.string.app_name))
                    AppLogger.i("SettingsActivity", "button test: nothing in 10 s (${vb.describeRoutes(this@SettingsActivity)})")
                    return
                }
                buttonTestHandler.postDelayed(this, 250L)
            }
        }
        buttonTestPoll = poll
        buttonTestHandler.post(poll)
    }

    // -- time format, units (SpeechPrefs) ----------------------------------------------------

    private fun bindSpeechPrefs() {
        val sm = settingsManager ?: return
        fun setUp(view: MaterialAutoCompleteTextView, values: List<String>, labels: List<String>, current: String, save: (String) -> Unit) {
            view.setAdapter(ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, labels))
            view.setText(labels[values.indexOf(current).coerceAtLeast(0)], false)
            view.setOnClickListener { view.showDropDown() }
            view.setOnItemClickListener { _, _, position, _ -> save(values[position]); updateTtsPreview() }
        }
        setUp(
            findViewById(R.id.dropdown_time_format),
            listOf(SpeechPrefs.SYSTEM, SpeechPrefs.TIME_12, SpeechPrefs.TIME_24),
            listOf(getString(R.string.pref_follow_phone), getString(R.string.pref_time_12h), getString(R.string.pref_time_24h)),
            sm.getTimeFormat(), sm::setTimeFormat,
        )
        setUp(
            findViewById(R.id.dropdown_units),
            listOf(SpeechPrefs.SYSTEM, SpeechPrefs.METRIC, SpeechPrefs.IMPERIAL),
            listOf(getString(R.string.pref_follow_phone), getString(R.string.pref_units_metric), getString(R.string.pref_units_imperial)),
            sm.getUnits(), sm::setUnits,
        )
    }

    // -- message, privacy and confirmation switches, location ----------------------------------

    private fun bindSimpleSwitchesAndLocation() {
        val sm = settingsManager ?: return
        fun bind(id: Int, get: () -> Boolean, set: (Boolean) -> Unit) {
            val row = findViewById<SwitchRow>(id) ?: return
            row.isChecked = get()
            row.onChange(set)
        }
        bind(R.id.switch_camera_save_copy, sm::isCameraSaveCopy, sm::setCameraSaveCopy)
        fun bindShown(id: Int, get: () -> Boolean, set: (Boolean) -> Unit) = bind(id, get) { on -> set(on); refreshPrivacySummary() }
        bindShown(R.id.switch_tell_phone_actions, sm::isTellPhoneActions, sm::setTellPhoneActions)
        bindShown(R.id.switch_share_alarms_timers, sm::isShareAlarmsTimers, sm::setShareAlarmsTimers)
        bindShown(R.id.switch_share_settings, sm::isShareSettings, sm::setShareSettings)
        bindShown(R.id.switch_share_contacts, sm::isShareContacts) { on ->
            // On waits for the permission; off is stored at once.
            if (on && !contactsGranted()) contactsPermission.launch(android.Manifest.permission.READ_CONTACTS) else sm.setShareContacts(on)
        }
        bind(R.id.switch_read_aloud, sm::isReadMessagesAloud, sm::setReadMessagesAloud)
        bind(R.id.switch_show_message_text, sm::isShowMessageText, sm::setShowMessageText)
        bind(R.id.switch_mark_read, sm::isMarkReadAfterReading, sm::setMarkReadAfterReading)
        bind(R.id.switch_send_without_yes, sm::isSendWithoutYes, sm::setSendWithoutYes)
        bindLocationMode()
        findViewById<MaterialButton>(R.id.btn_read_apps)?.setOnClickListener { chooseReadApps() }
    }

    /** "Location for the assistant": four choices and the map picker for the fixed place (location/LocationMode). */
    private fun bindLocationMode() {
        val sm = settingsManager ?: return
        val group = findViewById<android.widget.RadioGroup>(R.id.radio_location_mode) ?: return
        refreshLocationMode()
        group.setOnCheckedChangeListener { _, id ->
            val mode = when (id) {
                R.id.radio_location_send -> app.wakelark.location.LocationMode.SEND
                R.id.radio_location_ask -> app.wakelark.location.LocationMode.ASK
                R.id.radio_location_fixed -> app.wakelark.location.LocationMode.FIXED
                else -> app.wakelark.location.LocationMode.NONE
            }
            if (mode == sm.getLocationMode()) return@setOnCheckedChangeListener
            sm.setLocationMode(mode)
            if (mode == app.wakelark.location.LocationMode.SEND || mode == app.wakelark.location.LocationMode.ASK) permissions?.askLocation()
            // Fixed place with nothing picked yet: go straight to the map.
            if (mode == app.wakelark.location.LocationMode.FIXED && sm.getFixedPlace() == null) pickFixedPlace()
            refreshLocationMode()
        }
        findViewById<MaterialButton>(R.id.btn_pick_fixed_place)?.setOnClickListener { pickFixedPlace() }
    }

    private fun pickFixedPlace() = startActivity(android.content.Intent(this, app.wakelark.location.PlacePickerActivity::class.java))

    /** Checks the saved mode and shows the picked place; also run on return from the map. */
    private fun refreshLocationMode() {
        val sm = settingsManager ?: return
        val group = findViewById<android.widget.RadioGroup>(R.id.radio_location_mode) ?: return
        val id = when (sm.getLocationMode()) {
            app.wakelark.location.LocationMode.SEND -> R.id.radio_location_send
            app.wakelark.location.LocationMode.ASK -> R.id.radio_location_ask
            app.wakelark.location.LocationMode.FIXED -> R.id.radio_location_fixed
            app.wakelark.location.LocationMode.NONE -> R.id.radio_location_none
        }
        if (group.checkedRadioButtonId != id) group.check(id)
        val place = sm.getFixedPlace()
        findViewById<android.widget.TextView>(R.id.tv_location_fixed_summary)?.text =
            if (place == null) getString(R.string.location_fixed_none_picked) else getString(R.string.location_fixed_picked, place.label)
    }

    /** "Keep listening after replies": a switch and its seconds, saved as they change. */
    private fun bindKeepListening() {
        val sm = settingsManager ?: return
        findViewById<SwitchRow>(R.id.switch_keep_listening)?.let { row ->
            row.isChecked = sm.isKeepListening()
            row.onChange(sm::setKeepListening)
        }
        fun stops(id: Int, stops: List<Float>, saved: Int, text: (Int) -> String, save: (Int) -> Unit) = findViewById<SliderRow>(id)?.run {
            useStops(stops) { text(it.toInt()) }
            value = saved.toFloat()
            setValueText(text(value.toInt()))
            onChange { v, fromUser -> setValueText(text(v.toInt())); if (fromUser) save(v.toInt()) }
        }
        stops(R.id.row_held_reply, DurationStops.HELD_REPLY_MIN, sm.getHeldReplyMinutes(), { getString(R.string.label_minutes_value, it) }, sm::setHeldReplyMinutes)
        stops(R.id.row_sleep_timer, DurationStops.SLEEP_TIMER_MIN, sm.getSleepTimerMinutes(), app.wakelark.service.SleepTimer::short, sm::setSleepTimerMinutes)
        stops(R.id.row_keep_listening, DurationStops.KEEP_LISTENING_S, sm.getKeepListeningSeconds(), { getString(R.string.label_keep_listening_value, it) }, sm::setKeepListeningSeconds)
    }

    /** The messaging apps seen so far, each ticked when it may be read aloud. */
    private fun chooseReadApps() {
        val sm = settingsManager ?: return
        val seen = sm.getMessageAppsSeen().entries.sortedBy { it.value.lowercase() }
        if (seen.isEmpty()) {
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle(R.string.read_apps_title)
                .setMessage(R.string.read_apps_empty)
                .setPositiveButton(R.string.read_apps_done, null)
                .show()
            return
        }
        val off = sm.getReadAppsOff()
        val checked = BooleanArray(seen.size) { seen[it].key !in off }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.read_apps_title)
            .setMultiChoiceItems(seen.map { it.value }.toTypedArray(), checked) { _, i, on -> checked[i] = on }
            .setPositiveButton(R.string.read_apps_done) { _, _ ->
                val ticked = seen.indices.filter { checked[it] }.map { seen[it].key }.toSet()
                sm.setReadAppsOff(app.wakelark.texts.ReadAloudPolicy.appsOffAfter(off, seen.map { it.key }, ticked))
            }
            .show()
    }
}

/**
 * Runs [write] for each pending item in [order]. An item leaves [pending] only once its write returned, so a failed
 * write is retried on the next save instead of being recorded as applied. Returns the number that failed.
 */
internal fun <T> commitEach(pending: MutableSet<T>, order: List<T>, write: (T) -> Unit): Int {
    var failed = 0
    for (item in order.filter { it in pending }) {
        try {
            write(item)
            pending -= item
        } catch (e: Exception) {
            failed++
            AppLogger.w("SettingsActivity", "save failed: ${e.message}")
        }
    }
    return failed
}
