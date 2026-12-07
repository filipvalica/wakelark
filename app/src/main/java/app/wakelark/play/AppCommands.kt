package app.wakelark.play

import android.content.Context
import android.os.SystemClock
import app.wakelark.navigation.ActivityStarter
import app.wakelark.settings.SettingsManager
import app.wakelark.texts.MessageListener
import app.wakelark.util.AppLogger

/** What [AppCommands] needs from the voice service: speech, the chat, and ending the conversation. */
interface AppCommandHost {
    /** The words the user said, into the chat. */
    fun userSaid(text: String)
    /** Say [line]; the follow-up window stays open (a question was asked). */
    fun ask(line: String)
    /** Say [line] and end the conversation. */
    fun sayAndEnd(line: String)
    /**
     * Say [line], end the conversation, then run [action] [afterMs] later, once the audio is free, so a player is not talked over.
     * [quiet]: no end cue, so the headset is let go the moment the line is said (a player waits for it, v51).
     */
    fun sayThen(line: String, afterMs: Long = 300L, quiet: Boolean = false, action: () -> Unit)
    /** The old behaviour of "play": the media keys to whatever played last. */
    fun resumeMedia(text: String)
    /** [action] runs after the line is said; [line] is chosen by the action's result, so it runs first. */
    fun runThenSayAndEnd(action: () -> String)
    /** Keep this command's result line open: the outcome is checked after the line is said. */
    fun holdResult() {}
    /** The checked outcome of a held result: logged once, [ok] false for a request that did not play. */
    fun playResult(said: String, ok: Boolean) {}
}

/**
 * "Play X", "open Spotify" and the "Which app?" question, run on the phone. VoiceService
 * holds one of these and adds only the branch that hands it a request.
 */
class AppCommands(private val context: Context, private val settings: SettingsManager, private val host: AppCommandHost) {
    private class Pending(val options: List<AppEntry>, val at: Long, val onPick: (AppEntry) -> Unit)
    private var pending: Pending? = null

    /** Called before parsing so "play X on <an app that is not in the table>" can name it. */
    fun refresh() = PlayLauncher.refreshLabels(context)

    private val watch = PlayWatch(context)
    private var cannotCheckTold = false

    /** After a play request: make sure the app really plays (PlayVerify), and say so when it does not. */
    private fun verify(app: PlayApp, cmd: PlayCommand, r: PlayLauncher.Played, said: String) {
        if (r.delivered.reached) {
            watch.start(app, cmd) { v ->
                // The Directive result line is written here, after the check, never when the request was sent.
                host.playResult(if (v.ok) said else v.line, v.ok)
                if (!v.ok) host.sayAndEnd(v.line)
                // Without notification access nothing was checked: say so once, so "Playing" is not taken as proof.
                else if (!v.checked) PlayReport.cannotCheckLine(cannotCheckTold)?.let { cannotCheckTold = true; host.sayAndEnd(it) }
            }
        } else host.playResult(said, false)
    }

    /** How long a player waits after the conversation ends: the headset link must be released first (VoiceService.MEDIA_AFTER_RELEASE_MS). */
    var playerDelayMs = 800L

    // ── play ───────────────────────────────────────────────

    fun play(text: String, cmd: PlayCommand) {
        // "Play my audiobook" with no podcast or audiobook app installed is plain "play", as it always was.
        if (cmd.isAnything && cmd.kind != Kind.MUSIC && cmd.serviceWords == null && PlayLauncher.installed(context).none { cmd.kind in it.kinds }) {
            host.resumeMedia(text)
            return
        }
        AppLogger.i(TAG, "Play: kind=${cmd.kind} focus=${cmd.focus} service=${cmd.serviceWords ?: "none"} (${cmd.query.length} chars)")
        val env = PlayLauncher.env(context, settings)
        val chosen = PlayTargets.choose(cmd, env)
        // "Play" with no app named and no player to talk to is the media key unless this app may open a screen now:
        // with the screen off the key still works, while a "tap to play" notification would not (v46 behaviour kept).
        if (chosen is PlayTargets.Target.Use && cmd.isAnything && cmd.serviceWords == null && !PlayLauncher.hasSession(context, chosen.app, cmd) && !canOpen()) {
            host.resumeMedia(text)
            return
        }
        host.userSaid(text)
        when (val t = chosen) {
            is PlayTargets.Target.Use -> start(cmd, t.app)
            is PlayTargets.Target.Ask -> {
                val remember = cmd.serviceWords == null && cmd.kind == Kind.MUSIC
                askWhich(t.options.map { AppEntry(it.label, it.pkg) }) { picked ->
                    val app = t.options.first { it.pkg == picked.pkg }
                    if (remember) { settings.setMusicApp(app.pkg); AppLogger.i(TAG, "Music app remembered: ${app.pkg}") }
                    start(cmd, app)
                }
            }
            is PlayTargets.Target.NotInstalled -> host.sayAndEnd(PlayReport.notInstalled(t.name))
            PlayTargets.Target.NoApp -> host.sayAndEnd(PlayReport.NO_APP)
        }
    }

    /**
     * Bare "play" with nothing to resume: when no player has a session and one music app is
     * known without asking (the setting, or the only one), start it. False leaves "play" to
     * the media keys, as before.
     */
    fun playBareIfNothingToResume(text: String): Boolean {
        // "No session" is only believed with notification access; without it the media key stays in charge.
        if (!PlayTargets.takeOverBarePlay(MessageListener.hasAccess(context), PlayLauncher.sessions(context).size, canOpen())) return false
        val env = PlayLauncher.env(context, settings)
        val use = PlayTargets.choose(PlayCommand(""), env) as? PlayTargets.Target.Use ?: return false
        host.userSaid(text)
        AppLogger.i(TAG, "Play with nothing to resume: starting ${use.app.pkg}")
        start(PlayCommand(""), use.app)
        return true
    }

    private fun start(original: PlayCommand, app: PlayApp) {
        val cmd = PlayReport.effective(original, app)
        val session = PlayLauncher.hasSession(context, app, cmd)
        val line = PlayReport.line(original, app, session)
        if (session || canOpen()) {
            host.holdResult()
            host.sayThen(line, playerDelayMs, quiet = true) {
                // The conversation has ended by now: a late line is said and ends it again, it does not reopen the mic.
                val r = PlayLauncher.execute(context, cmd, app)
                if (r.delivered == Delivered.NOTIFIED) { host.playResult(PlayReport.TAP_LINE, false); host.sayAndEnd(PlayReport.TAP_LINE) }
                else if (r.delivered == Delivered.NOTHING) { host.playResult(PlayReport.couldNotStart(app), false); host.sayAndEnd(PlayReport.couldNotStart(app)) }
                else verify(app, cmd, r, line)
            }
            return
        }
        host.runThenSayAndEnd {
            val r = PlayLauncher.execute(context, cmd, app)
            val said = PlayReport.afterOutcome(line, cmd, app, r.delivered)
            if (r.delivered.reached) host.holdResult()
            verify(app, cmd, r, said)
            said
        }
    }

    private fun canOpen() = ActivityStarter.canOpenNow(context)

    // ── open an app ────────────────────────────────────────

    /**
     * False when the words are not for this command after all ("start" and "run" with no such app, a long
     * name): the assistant gets them. [fromAssistant] is its own `[[do: open X]]`: only apps on the
     * "Apps the assistant can open" list open, and its words never go back to it (OpenAppPolicy).
     */
    fun open(text: String, cmd: OpenAppCommand, fromAssistant: Boolean = false): Boolean {
        val apps = AppLauncher.launcherApps(context)
        when (val d = OpenAppPolicy.decide(cmd, apps, settings.getAssistantOpenApps(), fromAssistant)) {
            is OpenAppPolicy.Decision.Open -> { host.userSaid(text); openApp(d.app) }
            is OpenAppPolicy.Decision.Ask -> {
                host.userSaid(text)
                askWhich(listOf(d.a, d.b), OpenAppCommand.closeQuestion(d.a.label, d.b.label)) { openApp(it) }
            }
            is OpenAppPolicy.Decision.NotOnList -> {
                host.userSaid(text)
                AppLogger.i(TAG, "Open app by the assistant: ${d.app.pkg} is not on the list")
                host.sayAndEnd(OpenAppPolicy.notOnList(d.app.label))
            }
            is OpenAppPolicy.Decision.NotFound -> {
                host.userSaid(text)
                AppLogger.i(TAG, "Open app: no match (${cmd.name.length} chars, ${d.options.size} suggestions)")
                val line = OpenAppPolicy.notFound(d.name, d.options)
                // A suggestion is asked as a question; the answer opens it.
                if (d.options.isEmpty()) host.sayAndEnd(line) else askWhich(d.options, line) { openApp(it) }
            }
            OpenAppPolicy.Decision.ToAssistant -> return false
        }
        return true
    }

    private fun openApp(app: AppEntry) {
        val intent = AppLauncher.launchIntent(context, app.pkg)
        if (intent == null) { host.sayAndEnd("I couldn't open ${app.label}."); return }
        val line = OpenAppCommand.report(app.label)
        if (canOpen()) {
            host.sayThen(line) {
                val d = AppLauncher.openOrNotify(context, intent, "open ${app.pkg}", "Open ${app.label}")
                AppLogger.i(TAG, "Open app ${app.pkg}: $d")
                if (d == Delivered.NOTIFIED) host.ask("Tap the notification to open it.")
                else if (d == Delivered.NOTHING) host.ask("I couldn't open ${app.label}. Try again when you stop.")
            }
            return
        }
        host.runThenSayAndEnd {
            val d = AppLauncher.openOrNotify(context, intent, "open ${app.pkg}", "Open ${app.label}")
            AppLogger.i(TAG, "Open app ${app.pkg}: $d")
            when (d) {
                Delivered.OPENED -> line
                Delivered.OPENED_AND_NOTIFIED -> "$line If nothing opens, tap the notification."
                Delivered.NOTIFIED -> "${app.label} is ready. Tap the notification to open it."
                else -> "I couldn't open ${app.label}. Try again when you stop."
            }
        }
    }

    // ── "Which app?" ───────────────────────────────────────

    private fun askWhich(options: List<AppEntry>, question: String = ChoiceAnswer.question(options.map { it.label }), onPick: (AppEntry) -> Unit) {
        pending = Pending(options, SystemClock.elapsedRealtime(), onPick)
        host.ask(question)
    }

    /** The answer to a question asked above; true when [text] was one. Anything else is a new request. */
    fun answer(text: String): Boolean {
        val p = pending ?: return false
        pending = null
        if (SystemClock.elapsedRealtime() - p.at > ANSWER_WINDOW_MS) return false
        return when (val r = ChoiceAnswer.parse(text, p.options.map { it.label })) {
            is ChoiceAnswer.Result.Pick -> { host.userSaid(text); p.onPick(p.options[r.index]); true }
            ChoiceAnswer.Result.Neither -> { host.userSaid(text); host.sayAndEnd("Okay."); true }
            ChoiceAnswer.Result.NotAnAnswer -> false
        }
    }

    companion object {
        private const val TAG = "AppCommands"
        private const val ANSWER_WINDOW_MS = 30_000L
    }
}
