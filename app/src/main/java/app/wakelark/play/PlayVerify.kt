package app.wakelark.play

/**
 * After a play request is sent, check that the app really started playing.
 *
 * 2026-11-03 14:13 to 14:17: "play Nelly's greatest hits on YouTube Music" opened the app (warm or
 * cold) and nothing played; the log only said `path=session` or `path=intent result=OPENED`, so the
 * phone had said "Playing ..." and stopped looking. Now the session's playback state is read:
 * playing (or starting) is done; not playing after [SEND_PLAY_AT_MS] gets one explicit play; still
 * not playing after [GIVE_UP_AT_MS] is said plainly.
 *
 * v52 (17:02 and 17:09 on 2026-11-03): YouTube Music answered the session's playFromSearch with state 7
 * (error), the bare play sent here then resumed its old queue, and the phone reported success for a
 * track nobody asked for. For a search, a bare play is never sent: an error, or still not playing at
 * [SEND_PLAY_AT_MS], falls back to the MEDIA_PLAY_FROM_SEARCH intent once; a search that plays something
 * else ([askedItem] says no) is said plainly.
 *
 * States are [android.media.session.PlaybackState] constants as plain ints for the JVM tests.
 */
object PlayVerify {
    const val STATE_PLAYING = 3
    const val STATE_BUFFERING = 6
    const val STATE_CONNECTING = 8
    const val STATE_ERROR = 7

    const val POLL_MS = 500L
    const val SEND_PLAY_AT_MS = 3_000L
    const val GIVE_UP_AT_MS = 6_500L
    /** An error state is believed after this long, so one left over from before the request is not. */
    const val ERROR_BELIEVED_AT_MS = 1_000L
    /** How long the intent fallback gets before the verdict. */
    const val FALLBACK_SETTLE_MS = 4_000L

    enum class Step { WAIT, SEND_PLAY, FALLBACK_INTENT, DONE, GIVE_UP, WRONG_ITEM }

    /**
     * [state]: the app's playback state, null when it has no session (yet). [canSeeSessions]: notification
     * access is on; without it nothing can be checked and the request is taken as sent.
     * [isSearch]: something specific was asked for (a bare play never answers it). [fellBackAtMs]: when the
     * intent fallback was sent, null if it was not. [mismatch]: the app is playing something other than what was asked.
     */
    fun next(
        elapsedMs: Long, state: Int?, sentPlay: Boolean, canSeeSessions: Boolean,
        isSearch: Boolean = false, fellBackAtMs: Long? = null, mismatch: Boolean = false,
    ): Step {
        if (!canSeeSessions) return Step.DONE
        val starting = state == STATE_PLAYING || state == STATE_BUFFERING || state == STATE_CONNECTING
        val settled = fellBackAtMs != null && elapsedMs - fellBackAtMs >= FALLBACK_SETTLE_MS
        if (starting) {
            if (!isSearch || !mismatch) return Step.DONE
            // Playing, but not the item: the old queue resumed. One more try by intent, then say so.
            if (fellBackAtMs == null) return if (elapsedMs >= SEND_PLAY_AT_MS) Step.FALLBACK_INTENT else Step.WAIT
            return if (settled) Step.WRONG_ITEM else Step.WAIT
        }
        if (isSearch) {
            val failed = (state == STATE_ERROR && elapsedMs >= ERROR_BELIEVED_AT_MS) ||
                (state != null && state != STATE_ERROR && elapsedMs >= SEND_PLAY_AT_MS)
            if (fellBackAtMs == null && failed) return Step.FALLBACK_INTENT
            if (elapsedMs >= GIVE_UP_AT_MS && (fellBackAtMs == null || settled)) return Step.GIVE_UP
            return Step.WAIT
        }
        return when {
            elapsedMs >= GIVE_UP_AT_MS -> Step.GIVE_UP
            state != null && !sentPlay && elapsedMs >= SEND_PLAY_AT_MS -> Step.SEND_PLAY
            else -> Step.WAIT
        }
    }

    private val STOP = setOf("a", "an", "the", "of", "by", "and", "my", "some", "play", "music", "songs", "song", "best", "greatest", "hits",
        "mix", "playlist", "album", "radio", "station", "on", "from", "for", "to", "in", "latest", "episode", "new", "top", "all", "time")

    private fun words(s: String): List<String> = s.lowercase().replace('\u2019', '\'').replace(Regex("'s\\b"), "")
        .replace(Regex("[^a-z0-9 ]"), " ").split(' ').filter { it.isNotEmpty() }

    /**
     * Whether what is playing is what was asked for: true when a distinctive word of [query] shows in the title, artist or
     * album; false when the metadata is there and shares none; null when it cannot be told (nothing to compare, or a
     * query of only generic words such as "greatest hits"), which counts as fine.
     */
    fun askedItem(query: String, title: String?, artist: String?, album: String?): Boolean? {
        val q = words(query).filter { it.length >= 3 && it !in STOP }
        if (q.isEmpty()) return null
        val meta = listOfNotNull(title, artist, album).flatMap { words(it) }.toSet()
        if (meta.isEmpty()) return null
        return q.any { it in meta }
    }
}

/**
 * The playback states seen in the 30 s after a request, as log lines on change only: settles whether a player
 * that "played 7 s, paused 1 s, repeated" (17:09 to 17:11) does it by itself or only on the car's side. It sends nothing.
 */
class PlayStateTrace(private val windowMs: Long = WINDOW_MS) {
    private var last: Int? = null
    private var seen = false
    var changes = 0
        private set

    fun active(elapsedMs: Long) = elapsedMs < windowMs

    /** A log line when [state] differs from the last one recorded (the first always logs), else null. */
    fun record(elapsedMs: Long, state: Int?): String? {
        if (!active(elapsedMs)) return null
        if (seen && state == last) return null
        val from = last
        val first = !seen
        seen = true; last = state
        if (!first) changes++
        return "t=${elapsedMs / 100 / 10.0}s state=${state ?: "none"}" + if (first) "" else " (was ${from ?: "none"})"
    }

    companion object { const val WINDOW_MS = 30_000L }
}
