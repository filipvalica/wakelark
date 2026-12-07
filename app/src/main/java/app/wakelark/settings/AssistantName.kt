package app.wakelark.settings

/**
 * The name the assistant answers to, set in Settings (2026-10-28 17:10: the app is going open
 * source, so "Isaac" cannot be fixed; whatever name the user picks replaces it in the UI, the
 * spoken lines, the server prompt and the wake phrase "hey <name>"). The app's own name is not
 * this: it is R.string.app_name and stays as it is.
 *
 * Pure, so the rules can be tested. [DEFAULT] keeps an untouched install exactly as before:
 * every function here returns its input unchanged for it.
 */
object AssistantName {
    const val DEFAULT = "Isaac"
    const val MAX_WORDS = 3
    const val MAX_LENGTH = 30

    /**
     * The current name, for code that has no settings object at hand (chat bubbles, the
     * request header). Set from [SettingsManager] at app start and on every change.
     */
    @Volatile var current: String = DEFAULT

    /**
     * The name as it will be used, or null when it is not one: trimmed, inner spaces
     * collapsed, 1 to [MAX_WORDS] words of letters and inner apostrophes ("O'Brien", not
     * "Sam'"), at most [MAX_LENGTH] characters. The user's casing is kept for display.
     */
    fun clean(raw: String): String? = shaped(raw)?.takeIf { commandWord(it) == null }

    /**
     * Words the phone's own commands are made of. A name made of one is swapped for "isaac" by
     * [forParsing] wherever it leads or ends a sentence, so with the name "Timer", "cancel the
     * timer" read "cancel the isaac" and stopped matching. Such names are
     * refused, with Settings saying which word.
     */
    val COMMAND_WORDS = setOf(
        "pause", "play", "stop", "skip", "next", "timer", "stopwatch", "lap", "cancel", "photo",
        "picture", "yes", "no", "over", "camera", "look", "back",
    )

    /** The first word of an otherwise valid name that is a [COMMAND_WORDS] word, or null. */
    fun commandWord(raw: String): String? =
        shaped(raw)?.split(' ')?.firstOrNull { it.lowercase() in COMMAND_WORDS }

    private fun shaped(raw: String): String? {
        val s = raw.replace('’', '\'').trim().replace(Regex("\\s+"), " ")
        if (s.isEmpty() || s.length > MAX_LENGTH) return null
        val words = s.split(' ')
        if (words.size > MAX_WORDS) return null
        if (words.any { w -> !w.first().isLetter() || !w.last().isLetter() || w.any { !it.isLetter() && it != '\'' } }) return null
        return s
    }

    fun isDefault(name: String) = name.equals(DEFAULT, ignoreCase = true)

    /** The wake phrase that goes with a name. */
    fun wakePhrase(name: String) = "Hey $name"

    /**
     * The wake phrase to keep after a rename: one that was "hey <old name>" (or blank) follows
     * the name; one the user typed themselves stays.
     */
    fun phraseAfterRename(current: String, oldName: String, newName: String): String =
        if (current.isBlank() || norm(current) == norm(wakePhrase(oldName))) wakePhrase(newName) else current

    /**
     * User-facing text with the assistant's name in it. Resource strings and spoken lines say
     * "Isaac"; this swaps the whole word for [name] and leaves the app's own name ([appName],
     * "Wakelark") alone, so "Allow the camera for Wakelark" is untouched.
     */
    fun personalize(text: String, name: String, appName: String): String {
        if (isDefault(name) || !text.contains(DEFAULT)) return text
        val guard = "\u0000"
        return text.replace(appName, guard)
            .replace(Regex("\\b$DEFAULT\\b"), name)
            .replace(guard, appName)
    }

    /** The name as a case-insensitive regex fragment: its words, any run of spaces or commas between. */
    private fun pattern(name: String) = name.trim().split(Regex("\\s+")).joinToString("[,\\s]+") { Regex.escape(it.lowercase()) }
        .let { if (isDefault(name)) "isaac" else it }

    /**
     * The spoken cue and the wake phrase caught at the start of a turn ("listening, hey Isaac
     * hey Isaac what time is it"). 2026-10-28 16:46:37: a repeated wake phrase was sent as the
     * question, so any number are stripped. For the default name this is the v37 pattern.
     */
    fun leadingEcho(name: String): Regex =
        Regex("^\\s*(?:(?:listening|listen)[.,!]?\\s*)?(?:(?:hey|hi|a)[,\\s]+${pattern(name)}[.,!?]?\\s*)*", RegexOption.IGNORE_CASE)

    /**
     * Text for the phone's own command parsers only (timer, stopwatch, photo, media, reply
     * seek and hold). Those take "isaac" as an address word ("isaac set a timer", "thanks
     * isaac"); with another name that word is the name, so a leading or trailing name is
     * swapped for "isaac" before parsing. What goes to the chat and the server is never this.
     *
     * [trailing] false swaps only a leading name, for parsers that also take words out of the
     * sentence (a call's contact name, a new text's body): "text Sam saying thanks Max" must
     * send "thanks Max" and "call Max" must look up the contact Max.
     */
    fun forParsing(text: String, name: String, trailing: Boolean = true): String {
        if (isDefault(name)) return text
        val p = pattern(name)
        val lead = text.replace(Regex("^(\\s*(?:(?:hey|hi|ok|okay)[,\\s]+)?)$p\\b", RegexOption.IGNORE_CASE), "$1isaac")
        return if (!trailing) lead else lead.replace(Regex("\\b$p([.,!?]*\\s*)$", RegexOption.IGNORE_CASE), "isaac$1")
    }

    private fun norm(s: String) = s.lowercase().replace(Regex("[^\\p{L}' ]"), " ").replace(Regex("\\s+"), " ").trim()
}
