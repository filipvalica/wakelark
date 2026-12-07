package app.wakelark.play

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import app.wakelark.texts.MessageListener
import app.wakelark.util.AppLogger

/**
 * Runs [PlayVerify] against the real sessions after a play request; one watch at a time. It also logs the
 * playback states for 30 s ([PlayStateTrace]) whatever the verdict, without acting on them.
 */
class PlayWatch(private val context: Context, private val handler: Handler = Handler(Looper.getMainLooper())) {
    private var tick: Runnable? = null
    private var traceTick: Runnable? = null

    fun cancel() {
        tick?.let { handler.removeCallbacks(it) }; tick = null
        traceTick?.let { handler.removeCallbacks(it) }; traceTick = null
    }

    /** What the check found: [ok] with the line to log, or not ok with the sentence to say. */
    class Verdict(val ok: Boolean, val line: String, val checked: Boolean = true)

    /** [cmd]: what was asked (a search is never answered with a bare play). [verdict] runs once, after the check. */
    fun start(app: PlayApp, cmd: PlayCommand, verdict: (Verdict) -> Unit) {
        cancel()
        val began = SystemClock.elapsedRealtime()
        var sent = false
        var fellBackAt: Long? = null
        val isSearch = !cmd.isAnything
        startTrace(app, began)
        lateinit var r: Runnable
        r = Runnable {
            val elapsed = SystemClock.elapsedRealtime() - began
            val see = MessageListener.hasAccess(context)
            val controller = if (see) PlayLauncher.controllerFor(context, app.pkg) else null   // one binder call per tick
            val state = controller?.playbackState?.state
            val now = if (isSearch) controller?.let { PlayLauncher.nowPlayingOf(it) } else null
            val mismatch = now != null && PlayVerify.askedItem(cmd.searchQuery, now.title, now.artist, now.album) == false
            when (PlayVerify.next(elapsed, state, sent, see, isSearch, fellBackAt, mismatch)) {
                PlayVerify.Step.DONE -> {
                    AppLogger.i(TAG, "${app.pkg}: ${if (see) "playing (state=$state) after ${elapsed}ms" else "cannot check (no notification access)"}")
                    tick = null
                    verdict(Verdict(true, cmd.report(app.name), checked = see))
                }
                PlayVerify.Step.SEND_PLAY -> {
                    sent = true
                    AppLogger.i(TAG, "${app.pkg}: not playing after ${elapsed}ms (state=$state), sending play")
                    PlayLauncher.sendPlay(context, app.pkg)
                    handler.postDelayed(r, PlayVerify.POLL_MS)
                }
                PlayVerify.Step.FALLBACK_INTENT -> {
                    val why = if (state == PlayVerify.STATE_ERROR) "error=${controller?.playbackState?.errorMessage ?: "none given"}" else "mismatch=$mismatch"
                    AppLogger.w(TAG, "${app.pkg}: search by session did not play (state=$state $why) after ${elapsed}ms, searching by intent")
                    val d = PlayLauncher.searchByIntent(context, cmd, app)
                    AppLogger.i(TAG, "${app.pkg}: fallback=$d")
                    if (d == null || d == Delivered.NOTHING) {
                        // Nothing was sent, so there is nothing to wait for.
                        tick = null
                        verdict(Verdict(false, PlayReport.notPlaying(app)))
                    } else if (d == Delivered.NOTIFIED) {
                        tick = null
                        verdict(Verdict(false, PlayReport.TAP_LINE))
                    } else {
                        fellBackAt = elapsed
                        handler.postDelayed(r, PlayVerify.POLL_MS)
                    }
                }
                PlayVerify.Step.WRONG_ITEM -> {
                    AppLogger.w(TAG, "${app.pkg}: playing, but not the asked item (state=$state) after ${elapsed}ms")
                    tick = null
                    verdict(Verdict(false, PlayReport.wrongItem(app, now?.title)))
                }
                PlayVerify.Step.GIVE_UP -> {
                    AppLogger.w(TAG, "${app.pkg}: still not playing after ${elapsed}ms (state=$state)")
                    tick = null
                    verdict(Verdict(false, PlayReport.notPlaying(app)))
                }
                PlayVerify.Step.WAIT -> handler.postDelayed(r, PlayVerify.POLL_MS)
            }
        }
        tick = r
        handler.postDelayed(r, PlayVerify.POLL_MS)
    }

    /** States on change for 30 s, no actions (the 7 s on / 1 s off loop of 17:09 to 17:11). */
    private fun startTrace(app: PlayApp, began: Long) {
        val trace = PlayStateTrace()
        lateinit var t: Runnable
        t = Runnable {
            val elapsed = SystemClock.elapsedRealtime() - began
            val see = MessageListener.hasAccess(context)
            val state = if (see) PlayLauncher.playbackState(context, app.pkg) else null
            trace.record(elapsed, state)?.let { line ->
                val err = if (state == PlayVerify.STATE_ERROR) " error=${PlayLauncher.playbackError(context, app.pkg) ?: "none given"}" else ""
                AppLogger.i(TAG, "[trace] ${app.pkg} $line$err")
            }
            if (trace.active(elapsed)) handler.postDelayed(t, TRACE_POLL_MS)
            else { AppLogger.i(TAG, "[trace] ${app.pkg} done: ${trace.changes} state changes in ${PlayStateTrace.WINDOW_MS / 1000}s"); traceTick = null }
        }
        traceTick = t
        handler.post(t)
    }

    companion object { private const val TAG = "PlayWatch"; private const val TRACE_POLL_MS = 500L }
}
