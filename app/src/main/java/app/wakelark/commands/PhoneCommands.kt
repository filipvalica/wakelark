package app.wakelark.commands

/**
 * The phone's own commands: everything VoiceService catches before a turn goes to the server
 * (requested 2026-10-27 17:00, "list the phone's own commands in Settings with an on/off
 * switch each"). This is the one list behind Settings, Phone commands, the Help screen and
 * "what can I say?", so they cannot drift apart.
 *
 * A command that is off is not caught on the phone: its words go to the assistant as an
 * ordinary turn. The assistant's own [[do: ...]] tags still run it, since those are the
 * assistant asking the phone, not phrases the phone overheard.
 *
 * [id] is stored in Settings: never rename one. "play" (Play by name) was folded into "media" in v61; a stored
 * "play" is ignored, so it reads as on. [switchable] false: "cancel" is the way out
 * of every conversation and "what can I say?" is how a user finds the rest, so neither can be
 * turned off.
 */
enum class PhoneCommand(
    val id: String,
    val title: String,
    /** The group as it reads inside a spoken sentence: "timers, the stopwatch, ...". */
    val spoken: String,
    val description: String,
    val examples: List<String>,
    val switchable: Boolean = true,
) {
    TIMERS("timers", "Timers", "timers",
        "Countdown timers and short reminders, up to a day.",
        listOf("Set a timer for 20 minutes for the pasta", "Remind me in 10 minutes to flip the steaks", "How much time is left", "Cancel the pasta timer")),
    STOPWATCH("stopwatch", "Stopwatch", "the stopwatch",
        "One stopwatch with laps.",
        listOf("Start the stopwatch", "Lap", "How long has the stopwatch been running", "Stop the stopwatch")),
    REMINDERS("reminders", "Reminders", "reminders",
        "Reminders at a clock time, with an alarm and a spoken line when they go off. \"Remind me in 10 minutes\" is under Timers.",
        listOf("Remind me at 5 pm to call Sam", "Remind me tomorrow morning to take out the trash", "What reminders do I have", "Cancel the reminder to call Sam")),
    CALENDAR("calendar", "Calendar", "the calendar",
        "Hear what is on the phone's calendar today or tomorrow, or your next event. Read-only; needs calendar access, asked the first time.",
        listOf("What's on my calendar today", "What's my schedule tomorrow", "Do I have any meetings today", "What's my next meeting")),
    PHOTO("photo", "Photos", "photos",
        "Take a photo with the back camera, or show the assistant what the camera sees.",
        listOf("Take a photo", "Take a look at this, is it wired right?", "Take a picture of that license plate", "What does that sign say")),
    SCREENSHOT("screenshot", "Screenshots", "screenshots",
        "Take a screenshot and send it to the assistant. Needs screen access in Settings, Permissions.",
        listOf("Take a screenshot", "Look at my screen", "What's on my screen?")),
    CAMERA_MODE("camera_mode", "Camera mode", "camera mode",
        "The live camera full screen while you talk.",
        listOf("Camera mode", "Look with me", "Watch me work", "Zoom in", "Zoom out", "Stop camera")),
    MEDIA("media", "Music and audio", "music",
        "Play a song, artist, playlist, podcast or audiobook by name, in the app you say or in your Music app, and control whatever is playing.",
        listOf("Play Nelly's greatest hits on YouTube Music", "Play the latest episode of Hardcore History", "Pause", "Skip", "Go back 30 seconds")),
    CALLS("calls", "Calls", "calls",
        "Voice command only: call a contact by name.",
        listOf("Call Alex", "Call Sam on her mobile")),
    TEXTS("texts", "Texts", "texts",
        "Voice commands only: send a new text, hear and answer the last one, or mute one chat for a while (\"mute this chat for an hour\", \"unmute Sam\", \"what's muted\"). New messages are still read aloud as they arrive; that is separate and follows notification access, not this switch.",
        listOf("Text Sam saying on my way", "Any new texts?", "Read my last text", "Reply to the last message")),
    OPEN_APP("open_app", "Open an app", "opening apps",
        "Open an app on the phone by its name.",
        listOf("Open Spotify", "Launch the calculator")),
    REPLY_CONTROLS("reply_controls", "Moving in a reply", "moving around in a reply",
        "Go back, repeat or skip ahead in the assistant's reply, and pause or carry on after interrupting it.",
        listOf("Go back", "Repeat that", "Start over", "Keep going")),
    PARKING("parking", "Parking", "parking",
        "Remember where you parked, find the car again, and time the meter.",
        listOf("Remember where I parked", "I parked here and take a photo", "Where did I park?", "Parking expires in 2 hours", "Forget where I parked")),
    ALARMS("alarms", "Alarms", "alarms",
        "Set an alarm at a clock time, hear your alarms, turn one or all off, and open the Alarms & timers screen (\"show my alarms\"). The alarms are Wakelark's own, so they can be turned off by voice; alarms set in the Clock app are managed there.",
        listOf("Wake me up at 6", "Set an alarm for 6:30 am", "Set an alarm in 8 hours", "What alarms do I have", "Cancel my 6 AM alarm")),
    VOLUME("volume", "Volume", "volume",
        "Change the media volume, or the call volume during a call. Scale of 0 to 10.",
        listOf("Volume up", "Louder", "Set volume to 5", "Volume 50 percent", "Mute", "What's the volume")),
    FLASHLIGHT("flashlight", "Flashlight", "the flashlight",
        "Turn the back flashlight on or off. It needs the camera free.",
        listOf("Flashlight on", "Turn off the flashlight", "Turn on the torch")),
    NAVIGATION("navigation", "Directions", "directions",
        "Start Google Maps navigation.",
        listOf("Navigate to the hardware store", "Take me home", "Walking directions to the library")),
    NEARBY("nearby", "Nearby search", "nearby searches",
        "Open a Maps search around you for the nearest place of a kind. Used while Share my location is off; when it is on, the assistant picks the place instead.",
        listOf("Nearest gas station", "Find a pharmacy near me", "Where's the closest hardware store")),
    HELP("help", "What can I say", "this list",
        "Hear what the phone does itself; the full list shows in the chat.",
        listOf("What can I say?", "What can you do?"), switchable = false),
    STOP("stop", "Stop listening", "cancelling",
        "End the conversation at once.",
        listOf("Cancel", "Stop listening", "Never mind"), switchable = false);

    companion object {
        fun byId(id: String): PhoneCommand? = entries.firstOrNull { it.id == id }

        /** Settings stores the ids that are off, comma-separated; new commands therefore start on. */
        fun offFrom(stored: String?): Set<PhoneCommand> =
            stored.orEmpty().split(',').mapNotNull { byId(it.trim()) }.filter { it.switchable }.toSet()

        fun store(off: Set<PhoneCommand>): String = off.filter { it.switchable }.sortedBy { it.ordinal }.joinToString(",") { it.id }

        /**
         * "What can I say?" out loud: one sentence naming what is on, then a pointer to the
         * chat, where [helpText] has the full list. Hearing every example would take a minute.
         */
        fun spokenSummary(off: Set<PhoneCommand>): String {
            val on = entries.filter { it.switchable && it !in off }.map { it.spoken }
            if (on.isEmpty()) return "Every phone command is turned off in Settings, so everything goes to the assistant. The full list is on screen."
            return "The phone handles ${joinSpoken(on)} itself, and anything else goes to the assistant. The full list is on screen."
        }

        /**
         * The full list: each command that is on, with examples, then what is off. [markdown]
         * for the chat (rendered with Markwon, where a single newline is only a space); plain
         * text for the Help screen.
         */
        fun helpText(off: Set<PhoneCommand>, markdown: Boolean = true): String {
            // The Help screen card has its own heading, so the intro line is for the chat only.
            val out = StringBuilder(if (markdown) "Things the phone does itself, with no server needed:\n" else "")
            for (c in entries.filter { it !in off }) out.append("\n").append(entryText(c, markdown)).append("\n")
            val offList = entries.filter { it in off }
            if (offList.isNotEmpty()) {
                out.append("\nTurned off in Settings, Phone commands (these go to the assistant): ")
                    .append(offList.joinToString(", ") { it.title }).append(".\n")
            }
            out.append("\nAnything else goes to the assistant.")
            return out.toString().trim()
        }

        fun entryText(c: PhoneCommand, markdown: Boolean = false): String {
            val head = if (markdown) "**${c.title}**: ${c.description}" else "${c.title}: ${c.description}"
            val bullet = if (markdown) "- " else "  \u2022 "
            return head + "\n" + c.examples.joinToString("\n") { "$bullet\"$it\"" }
        }

        private fun joinSpoken(items: List<String>): String = when (items.size) {
            1 -> items[0]
            2 -> "${items[0]} and ${items[1]}"
            else -> items.dropLast(1).joinToString(", ") + ", and " + items.last()
        }
    }
}
