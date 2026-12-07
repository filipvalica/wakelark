package app.wakelark.state

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.os.SystemClock
import app.wakelark.play.AppLauncher
import app.wakelark.settings.SettingsManager
import app.wakelark.util.AppLogger
import app.wakelark.util.BuildInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * Keeps the server's copy of the phone's state (state/PhoneState) current. The document is
 * built here from the app list and the settings; it goes out when its hash changes (app start,
 * a setting changed, an app installed or removed), when a turn's response says the server's copy
 * is stale, and when the assistant asks with `[[do: refresh phone state]]`. Every turn carries
 * [hashHeader]. Nothing here ever fails a turn: a send that does not work is logged and
 * tried again later.
 */
object PhoneStateSync {
    private const val TAG = "PhoneStateSync"
    private const val APPS_TTL_MS = 10 * 60_000L
    private const val DEBOUNCE_MS = 2_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val policy = StatePolicy()
    private val client by lazy { OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).build() }
    @Volatile private var settings: SettingsManager? = null
    private var appContext: Context? = null
    @Volatile private var apps: List<app.wakelark.play.AppEntry> = emptyList()
    @Volatile private var appsAt = Long.MIN_VALUE
    @Volatile private var pending: Job? = null
    // A "send again" request is not lost when an ordinary change reschedules the debounce.
    @Volatile private var wantForced = false
    // SharedPreferences keeps its listeners weakly: hold this one for the life of the process.
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> scheduleSync(forced = false, "setting changed") }

    /** Call once from Application.onCreate. */
    fun start(context: Context, settings: SettingsManager) {
        this.appContext = context.applicationContext
        this.settings = settings
        try { settings.registerChangeListener(prefsListener) } catch (e: Exception) { AppLogger.w(TAG, "settings listener skipped: ${e.javaClass.simpleName}") }
        try {
            val f = IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED); addAction(Intent.ACTION_PACKAGE_REMOVED); addAction(Intent.ACTION_PACKAGE_REPLACED)
                addDataScheme("package")
            }
            appContext!!.registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(c: Context?, i: Intent?) { appsAt = Long.MIN_VALUE; scheduleSync(forced = false, "app list changed") }
            }, f)
        } catch (e: Exception) { AppLogger.w(TAG, "package receiver skipped: ${e.javaClass.simpleName}") }
        scheduleSync(forced = false, "app start")
    }

    /** The value of `x-state-hash` for this turn. Null when the state cannot be built; the header is then left out. */
    fun hashHeader(): String? = try {
        current()?.hash?.also { h -> if (policy.shouldSend(h, SystemClock.elapsedRealtime(), forced = false)) scheduleSync(forced = false, "turn") }
    } catch (e: Exception) { AppLogger.w(TAG, "state hash skipped: ${e.javaClass.simpleName}"); null }

    /** A turn's response said `x-phone-state: stale`. */
    fun onStale() = scheduleSync(forced = true, "server asked")

    /** A command was run or finished (state/ActionLog): the list the assistant reads changed. */
    fun actionsChanged() = scheduleSync(forced = false, "action")

    /** A timer, alarm or reminder was set, ended or cancelled (timers/TimerManager): the lists the assistant reads changed. */
    fun timersChanged() = scheduleSync(forced = false, "timers")

    /** The assistant asked with `[[do: refresh phone state]]`. */
    fun refresh() = scheduleSync(forced = true, "assistant asked")

    private fun current(): PhoneState.Doc? {
        val s = settings ?: return null
        val ctx = appContext ?: return null
        val now = SystemClock.elapsedRealtime()
        if (appsAt == Long.MIN_VALUE || now - appsAt > APPS_TTL_MS) {
            apps = AppLauncher.launcherApps(ctx)
            appsAt = now
        }
        val (alarms, timers) = PhoneState.alarmsAndTimers(app.wakelark.timers.TimerManager.list(ctx))
        return PhoneState.build(PhoneState.Input(
            appVersion = BuildInfo.LABEL,
            installed = apps,
            allowedPkgs = s.getAssistantOpenApps(),
            musicApp = s.getMusicApp(),
            time = if (s.is24Hour()) "24h" else "12h",
            units = s.resolvedUnits(),
            writeMode = s.writeModeHeader(),
            commandsOff = app.wakelark.commands.PhoneCommand.store(s.getCommandsOff()).split(',').filter { it.isNotBlank() },
            reminderDelivery = s.getReminderDelivery().stored,
            permissions = try { app.wakelark.setup.AppPermissions.grants(ctx) } catch (e: Exception) { AppLogger.w(TAG, "permissions skipped: ${e.javaClass.simpleName}"); emptyMap() },
            recentActions = ActionLog.forState(s.isTellPhoneActions()),
            share = PhoneState.Share(s.isTellPhoneActions(), s.isShareAlarmsTimers(), s.isShareSettings(), s.isShareContacts(), s.getMessageSharing().stored),
            alarms = alarms, timers = timers,
            personality = s.getAssistantPersonality(), aboutMe = s.getAboutMe(),
            settings = try { app.wakelark.settings.SettingsCatalog(ctx).snapshot(s, apps) } catch (e: Exception) { AppLogger.w(TAG, "settings section skipped: ${e.javaClass.simpleName}"); emptyList() },
        ))
    }

    @Synchronized
    private fun scheduleSync(forced: Boolean, why: String) {
        if (settings == null) return
        if (forced) wantForced = true
        pending?.cancel()
        pending = scope.launch {
            delay(DEBOUNCE_MS)
            val f = wantForced
            wantForced = false
            send(f, if (f && !forced) "asked" else why)
        }
    }

    private fun send(forced: Boolean, why: String) {
        val s = settings ?: return
        val url = s.getServerUrl()
        if (url.isBlank()) return
        val doc = try { current() } catch (e: Exception) { AppLogger.w(TAG, "state not built: ${e.javaClass.simpleName}"); null } ?: return
        val now = SystemClock.elapsedRealtime()
        if (!policy.shouldSend(doc.hash, now, forced)) return
        val ok = try {
            client.newCall(PhoneStateRequest.request(url, s.getApiToken(), doc.body)).execute().use { it.isSuccessful }
        } catch (e: Exception) {
            AppLogger.d(TAG, "state send failed: ${e.javaClass.simpleName}")
            false
        }
        policy.recordAttempt(doc.hash, now, ok)
        AppLogger.i(TAG, "Phone state ${if (ok) "sent" else "not sent"} ($why, ${doc.hash}, ${doc.body.length} chars)")
    }
}
