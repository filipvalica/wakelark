package app.wakelark.debug

import android.app.Activity
import android.app.Application
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.IBinder
import app.wakelark.service.VoiceService
import app.wakelark.settings.PhoneCommandsActivity
import app.wakelark.settings.SettingsActivity
import app.wakelark.settings.SettingsManager
import app.wakelark.settings.SettingsPage
import app.wakelark.testmark.TestMarkNotifier
import app.wakelark.testmark.TestMarkReceiver
import app.wakelark.ui.HelpActivity
import app.wakelark.util.AppLogger
import java.lang.ref.WeakReference

/**
 * Test hook for tools/emu-smoke.sh. Compiled into the emulator build only
 * (src/emulator, `./gradlew assembleEmulator`); the debug APK that ships and the release build have neither this class nor its manifest entry.
 *
 * One broadcast action, the command in the `cmd` extra:
 *   adb shell am broadcast -n app.wakelark/.debug.DebugHooks -a app.wakelark.debug.HOOK --es cmd wake
 *
 *   config   --es url http://127.0.0.1:PORT   point the app at a stub bridge, mark setup done, voice mode on
 *   start                                       start the voice service (it is not exported, so the shell cannot)
 *   wake                                        a fake "hey ..." (the wake callback)
 *   say      --es text "..."                    a recognized utterance: the stand-in recognizer (StubSpeech) answers the open listen with it
 *   stt      --es mode ok|error5                what the stand-in recognizer does on the next start
 *   directive --es text "..."                   a phone directive, as if the server reply carried [[do: text]]
 *   open     --es name settings|phonecommands|help   start that screen (they are not exported)
 *   page     --es name ALL|<SettingsPage name>  open each Settings page on the Settings screen on top
 *   reply    --es text "..."                    a finished reply as the notification code sees it (a test card step shows the mark buttons)
 *   tap      --es result pass|fail|skip         a tap on that mark button of the test card notification
 *   status                                      log the service flags
 *
 * Every command ends in one log line, tag DebugHook: "<cmd> ok ..." or "<cmd> failed: <why>".
 * The service is reached by binding to it and calling its private entry points by name, so the
 * production class carries no test code; if one is renamed the command reports "failed: no method".
 */
class DebugHooks : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val cmd = intent.getStringExtra("cmd") ?: return done("?", "failed: no cmd extra")
        watchSettings(app)
        try {
            when (cmd) {
                "config" -> config(app, intent.getStringExtra("url") ?: "")
                "start" -> {
                    app.startForegroundService(Intent(app, VoiceService::class.java).setAction(VoiceService.ACTION_START))
                    done(cmd, "ok")
                }
                "open" -> {
                    // The screens are not exported, so the shell cannot start them; the app can, while it is in front.
                    val cls = when (intent.getStringExtra("name")) {
                        "settings" -> SettingsActivity::class.java
                        "phonecommands" -> PhoneCommandsActivity::class.java
                        "help" -> HelpActivity::class.java
                        else -> null
                    } ?: return done(cmd, "failed: unknown screen")
                    app.startActivity(Intent(app, cls).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    done(cmd, "ok")
                }
                "page" -> pages(intent.getStringExtra("name") ?: "ALL")
                "wake" -> onService(app, cmd) { svc -> invoke(svc, "onWakeWordDetected") }
                "say" -> {
                    val text = intent.getStringExtra("text") ?: ""
                    if (StubSpeech.hear(text)) done(cmd, "ok") else done(cmd, "failed: the recognizer is not listening")
                }
                "stt" -> { StubSpeech.mode = intent.getStringExtra("mode") ?: "ok"; done(cmd, "ok mode=${StubSpeech.mode}") }
                "directive" -> onService(app, cmd) { svc -> invoke(svc, "runPhoneDirective", intent.getStringExtra("text") ?: "") }
                "reply" -> {
                    TestMarkNotifier.onReply(app, intent.getStringExtra("text") ?: "")
                    done(cmd, "ok")
                }
                "tap" -> {
                    app.sendBroadcast(Intent(app, TestMarkReceiver::class.java)
                        .setAction(TestMarkNotifier.ACTION_MARK)
                        .putExtra(TestMarkNotifier.EXTRA_RESULT, intent.getStringExtra("result") ?: ""))
                    done(cmd, "ok")
                }
                "status" -> onService(app, cmd) { svc ->
                    "voiceActive=${field(svc, "isVoiceActive")} turnInFlight=${field(svc, "turnInFlight")} enginesStarted=${field(svc, "enginesStarted")}"
                }
                else -> done(cmd, "failed: unknown command")
            }
        } catch (e: Throwable) {
            done(cmd, "failed: ${e.javaClass.simpleName} ${e.message}")
        }
    }

    private fun config(app: Context, url: String) {
        val s = SettingsManager.getInstance(app)
        s.setServerAddress(url)
        s.setApiToken("")
        s.setDiagUpload(false)
        s.setSetupDone()
        s.setFirstRunDone()
        s.setVoiceModeEnabled(true)
        done("config", "ok url=$url")
    }

    /** Binds to the running service, runs [block] on the main thread, reports its result, unbinds. */
    private fun onService(app: Context, cmd: String, block: (VoiceService) -> Any?) {
        val conn = object : android.content.ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                try {
                    val svc = (binder as VoiceService.VoiceBinder).getService()
                    done(cmd, "ok ${block(svc) ?: ""}".trim())
                } catch (e: Throwable) {
                    done(cmd, "failed: ${(e.cause ?: e).javaClass.simpleName} ${(e.cause ?: e).message}")
                } finally {
                    try { app.unbindService(this) } catch (_: Exception) {}
                }
            }
            override fun onServiceDisconnected(name: ComponentName) {}
        }
        if (!app.bindService(Intent(app, VoiceService::class.java), conn, 0)) done(cmd, "failed: service not running")
    }

    private fun invoke(svc: Any, name: String, vararg args: Any?): String? {
        val m = svc.javaClass.declaredMethods.firstOrNull { it.name == name && it.parameterCount == args.size }
            ?: throw NoSuchMethodException("no method $name/${args.size}")
        m.isAccessible = true
        m.invoke(svc, *args)
        return null
    }

    /** A service field, or a per-conversation one in its `conv` holder (service/Conversation.kt). */
    private fun field(svc: Any, name: String): Any? {
        val own = svc.javaClass.declaredFields.firstOrNull { it.name == name }
        if (own != null) return own.also { it.isAccessible = true }.get(svc)
        val conv = svc.javaClass.getDeclaredField("conv").also { it.isAccessible = true }.get(svc)!!
        return conv.javaClass.getDeclaredField(name).also { it.isAccessible = true }.get(conv)
    }

    // -- Settings pages ------------------------------------------------------------------

    private fun pages(which: String) {
        val a = settingsActivity?.get() ?: return done("page", "failed: Settings screen is not on top")
        val wanted = if (which == "ALL") SettingsPage.entries.filter { it.layoutId != 0 } else listOfNotNull(SettingsPage.fromName(which))
        if (wanted.isEmpty()) return done("page", "failed: no page $which")
        a.runOnUiThread {
            for (p in wanted) {
                val ok = try {
                    val m = a.javaClass.declaredMethods.first { it.name == "showPage" && it.parameterCount == 1 }.also { it.isAccessible = true }
                    m.invoke(a, p)
                    val f = a.javaClass.getDeclaredField("currentPage").also { it.isAccessible = true }
                    f.get(a) == p
                } catch (e: Throwable) {
                    AppLogger.i(TAG, "page ${p.name} failed: ${(e.cause ?: e).javaClass.simpleName} ${(e.cause ?: e).message}")
                    false
                }
                AppLogger.i(TAG, "page ${p.name} ${if (ok) "ok" else "failed"}")
            }
            done("page", "ok ${wanted.size} pages")
        }
    }

    companion object {
        private const val TAG = "DebugHook"
        @Volatile private var settingsActivity: WeakReference<Activity>? = null
        @Volatile private var watching = false

        private fun done(cmd: String, result: String) = AppLogger.i(TAG, "$cmd $result")

        /** Remembers the Settings screen while it is resumed, so "page" can drive it. */
        private fun watchSettings(app: Context) {
            if (watching) return
            watching = true
            (app as Application).registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
                override fun onActivityResumed(a: Activity) {
                    if (a is SettingsActivity) settingsActivity = WeakReference(a)
                }
                override fun onActivityPaused(a: Activity) {}
                override fun onActivityCreated(a: Activity, b: Bundle?) {}
                override fun onActivityStarted(a: Activity) {}
                override fun onActivityStopped(a: Activity) {}
                override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
                override fun onActivityDestroyed(a: Activity) {}
            })
        }
    }
}
