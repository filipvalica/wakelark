package app.wakelark.play

/** How a play request reached the app (logged), and what the phone says about it. */
enum class Delivered {
    SESSION, OPENED, OPENED_AND_NOTIFIED, NOTIFIED, NOTHING;

    /** The request got to the app, so its playback can be checked. */
    val reached get() = this == SESSION || this == OPENED || this == OPENED_AND_NOTIFIED
}

/**
 * The one spoken line per request: short, before the music starts, and honest about what
 * the phone could not do. Pure, so the lines are table-tested.
 */
object PlayReport {
    /** Audible and Libby cannot be searched from outside: a named book becomes "resume it" and the line says so. */
    fun effective(cmd: PlayCommand, app: PlayApp): PlayCommand =
        if (app.service?.searchable == false && cmd.query.isNotEmpty())
            cmd.copy(query = "", latest = false, focus = PlayCommand.Focus.ANY, artist = null)
        else cmd

    /** Said before the request is sent. [hasSession]: the app has a live player to talk to. */
    fun line(original: PlayCommand, app: PlayApp, hasSession: Boolean): String = when {
        !hasSession && !app.handlesSearch -> "Opening ${app.name}. It can't start playing on its own."
        original.query.isNotEmpty() && app.service?.searchable == false -> "Resuming ${app.name}. It can't search by voice."
        else -> original.report(app.name)
    }

    /** The line once the result is known, for the case where it is spoken after the attempt. */
    fun afterOutcome(line: String, cmd: PlayCommand, app: PlayApp, d: Delivered): String = when (d) {
        Delivered.SESSION, Delivered.OPENED -> line
        Delivered.OPENED_AND_NOTIFIED -> "$line If nothing opens, tap the notification."
        Delivered.NOTIFIED -> (if (cmd.query.isEmpty()) "Ready on ${app.name}." else "${cmd.query} is ready on ${app.name}.") + " " + TAP_LINE
        Delivered.NOTHING -> couldNotStart(app)
    }

    fun couldNotStart(app: PlayApp) = "I couldn't start ${app.name}. Try again when you stop."
    /** Said when a play request was sent but the app is still not playing a few seconds later. */
    fun notPlaying(app: PlayApp) = "${app.name} didn't start playing. Tap play in the app."
    /** Said when the app plays, but not what was asked for (the old queue came back, v51 17:02). */
    fun wrongItem(app: PlayApp, title: String?) =
        if (title.isNullOrBlank()) "${app.name} is playing, but it may not be what you asked for."
        else "${app.name} is playing $title, which may not be what you asked for."
    /** Said once after "Playing ..." when notification access is off, so the phone cannot see whether playback started. */
    const val CANNOT_CHECK = "I can't check that it started, because notification access is off. Turn it on in Settings to hear about a failed start."
    fun cannotCheckLine(alreadyTold: Boolean): String? = if (alreadyTold) null else CANNOT_CHECK
    const val TAP_LINE = "Tap the notification to play."

    fun notInstalled(name: String) = "$name isn't installed on this phone."
    const val NO_APP = "I couldn't find a music app on this phone."
}
