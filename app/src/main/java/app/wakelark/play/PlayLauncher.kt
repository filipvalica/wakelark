package app.wakelark.play

import android.app.SearchManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.os.Bundle
import android.provider.MediaStore
import app.wakelark.settings.SettingsManager
import app.wakelark.texts.MessageListener
import app.wakelark.util.AppLogger

/**
 * The Android side of "play X": finds the installed audio apps and sends the request, in this
 * order (the path that ran is logged, never the words):
 *  (a) the app has a live media session: [MediaController.TransportControls.playFromSearch], which
 *      works with the screen off and needs no screen of its own;
 *  (b) the app handles MEDIA_PLAY_FROM_SEARCH: that intent with the package set, through
 *      [AppLauncher] (so the background-start rule and the tap notification apply);
 *  (c) the app can only be opened: its launcher intent, the same way.
 */
object PlayLauncher {
    private const val TAG = "PlayLauncher"
    /** Handles the intent but is not somewhere to play music. */
    private val NOT_PLAYERS = setOf("com.google.android.googlequicksearchbox", "com.google.android.gms")
    private const val LABEL_REFRESH_MS = 60_000L
    private var labelsAt = 0L

    enum class Path { SESSION, INTENT, LAUNCH, NONE }
    data class Played(val path: Path, val delivered: Delivered)

    private val handlerIntent get() = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)

    /** Table apps that are installed, plus every other app that handles play-from-search. */
    fun installed(context: Context): List<PlayApp> {
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val handlers = pm.queryIntentActivities(handlerIntent, 0)
            .mapNotNull { ri -> ri.activityInfo?.packageName?.let { it to ri.loadLabel(pm).toString() } }
            .filter { it.first != context.packageName && it.first !in NOT_PLAYERS }
            .toMap()
        val out = mutableListOf<PlayApp>()
        for (s in MusicServices.ALL) {
            val launch = pm.getLaunchIntentForPackage(s.pkg)
            if (launch == null && s.pkg !in handlers) continue
            val label = handlers[s.pkg] ?: try { pm.getApplicationInfo(s.pkg, 0).loadLabel(pm).toString() } catch (_: Exception) { s.name }
            out += PlayApp(s.pkg, label, s, handlesSearch = s.pkg in handlers, hasLauncher = launch != null)
        }
        for ((pkg, label) in handlers) {
            if (out.any { it.pkg == pkg }) continue
            out += PlayApp(pkg, label, null, handlesSearch = true, hasLauncher = pm.getLaunchIntentForPackage(pkg) != null)
        }
        return out
    }

    /** Lets [PlayCommand.parse] name apps that are not in the table; at most once a minute. */
    fun refreshLabels(context: Context) {
        val now = System.currentTimeMillis()
        if (now - labelsAt < LABEL_REFRESH_MS) return
        labelsAt = now
        InstalledPlayApps.labels = try { installed(context).filter { it.service == null }.map { it.label } } catch (e: Exception) { emptyList() }
    }

    /** Live media sessions, most important first, without this app. Empty without notification access. */
    fun sessions(context: Context): List<MediaController> = try {
        val msm = context.getSystemService(MediaSessionManager::class.java)
        msm?.getActiveSessions(ComponentName(context, MessageListener::class.java)).orEmpty().filter { it.packageName != context.packageName }
    } catch (e: SecurityException) {
        AppLogger.i(TAG, "no notification access, so no media sessions")
        emptyList()
    } catch (e: Exception) {
        AppLogger.e(TAG, "media sessions unavailable", e)
        emptyList()
    }

    fun env(context: Context, settings: SettingsManager): PlayEnv =
        PlayEnv(installed(context), sessions(context).map { it.packageName }, settings.getMusicApp())

    /** The app's live media session, or null: one binder call, so a caller that needs several fields reads them from this one controller. */
    fun controllerFor(context: Context, pkg: String) = sessions(context).firstOrNull { it.packageName == pkg }

    /** The app's playback state ([android.media.session.PlaybackState] constant), null without a live session. */
    fun playbackState(context: Context, pkg: String): Int? = controllerFor(context, pkg)?.playbackState?.state

    /** What the app's session says is playing; fields are null when it gives none. */
    data class NowPlaying(val title: String?, val artist: String?, val album: String?)

    fun nowPlaying(context: Context, pkg: String): NowPlaying? = controllerFor(context, pkg)?.let { nowPlayingOf(it) }

    fun nowPlayingOf(c: android.media.session.MediaController): NowPlaying? {
        val m = c.metadata ?: return null
        return NowPlaying(
            m.getString(android.media.MediaMetadata.METADATA_KEY_TITLE),
            m.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST) ?: m.getString(android.media.MediaMetadata.METADATA_KEY_ALBUM_ARTIST),
            m.getString(android.media.MediaMetadata.METADATA_KEY_ALBUM),
        )
    }

    /** The error text the app gave with state 7 (ERROR), for the log: why a session search was refused. */
    fun playbackError(context: Context, pkg: String): String? =
        controllerFor(context, pkg)?.playbackState?.errorMessage?.toString()

    /**
     * The search by intent, aimed at the app: what a search falls back to when the session refused it.
     * Never a bare play. Null when the app does not handle the intent.
     */
    fun searchByIntent(context: Context, cmd: PlayCommand, app: PlayApp, logPath: String = "intent-fallback"): Delivered? {
        if (!app.handlesSearch) return null
        val intent = searchIntent(cmd, app.pkg)
        if (intent.resolveActivity(context.packageManager) == null) return null
        val d = AppLauncher.openOrNotify(context, intent, "play ${app.pkg}", cmd.tapTitle(app.name))
        AppLogger.i(TAG, "path=$logPath ${app.pkg} focus=${cmd.focus} kind=${cmd.kind} result=$d")
        return d
    }

    /** One explicit play to the app's live session; false when it has none. */
    fun sendPlay(context: Context, pkg: String): Boolean {
        val c = controllerFor(context, pkg) ?: return false
        c.transportControls.play()
        return true
    }

    /** Session actions (PlaybackState.ACTION_*, as plain numbers so this stays testable). */
    const val ACTION_PLAY = 4L
    const val ACTION_PLAY_PAUSE = 512L
    const val ACTION_PLAY_FROM_SEARCH = 2048L

    /**
     * Whether a live session can take the request: a search needs ACTION_PLAY_FROM_SEARCH (browsers,
     * video and some audiobook apps have a session without it), "anything" needs a play action.
     * [actions] is null when the session has no playback state yet; "anything" still tries then.
     */
    fun sessionCanTake(isAnything: Boolean, actions: Long?): Boolean =
        if (isAnything) actions == null || actions and (ACTION_PLAY or ACTION_PLAY_PAUSE) != 0L
        else actions != null && actions and ACTION_PLAY_FROM_SEARCH != 0L

    private fun usable(c: MediaController, cmd: PlayCommand) = sessionCanTake(cmd.isAnything, c.playbackState?.actions)

    fun hasSession(context: Context, app: PlayApp, cmd: PlayCommand): Boolean =
        sessions(context).any { it.packageName == app.pkg && usable(it, cmd) }

    /** The intent MEDIA_PLAY_FROM_SEARCH for [cmd], aimed at [pkg]. */
    fun searchIntent(cmd: PlayCommand, pkg: String): Intent =
        Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
            .setPackage(pkg)
            .putExtra(SearchManager.QUERY, cmd.searchQuery)
            .also { i -> cmd.extras().forEach { (k, v) -> i.putExtra(k, v) } }
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private fun searchExtras(cmd: PlayCommand) = Bundle().also { b -> cmd.extras().forEach { (k, v) -> b.putString(k, v) } }

    /** Sends [cmd] to [app]. [cmd] is already [PlayReport.effective]. */
    fun execute(context: Context, cmd: PlayCommand, app: PlayApp): Played {
        val controller = sessions(context).firstOrNull { it.packageName == app.pkg && usable(it, cmd) }
        if (controller != null) {
            if (cmd.isAnything) controller.transportControls.play()
            else controller.transportControls.playFromSearch(cmd.searchQuery, searchExtras(cmd))
            AppLogger.i(TAG, "path=session ${app.pkg} focus=${cmd.focus} kind=${cmd.kind} anything=${cmd.isAnything}")
            return Played(Path.SESSION, Delivered.SESSION)
        }
        searchByIntent(context, cmd, app, "intent")?.let { return Played(Path.INTENT, it) }
        val launch = AppLauncher.launchIntent(context, app.pkg)
        if (launch != null) {
            val d = AppLauncher.openOrNotify(context, launch, "open ${app.pkg}", "Open ${app.name}")
            AppLogger.i(TAG, "path=launch ${app.pkg} result=$d")
            return Played(Path.LAUNCH, d)
        }
        AppLogger.w(TAG, "path=none ${app.pkg}")
        return Played(Path.NONE, Delivered.NOTHING)
    }
}
