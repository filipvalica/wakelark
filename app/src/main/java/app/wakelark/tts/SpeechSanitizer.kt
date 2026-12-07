package app.wakelark.tts

/**
 * Turns reply text into text a speech engine reads well: drops emoji, code fences and markup,
 * spells digit ids as digits, removes URLs.
 *
 * Order of the text cleaners, as AndroidTtsEngine.spokenForm runs them:
 * 1. stripUrls runs first, in every mode.
 * 2. In the Custom Rules mode, ttsSanitizeText runs next. It starts with SpeechNormalizer
 *    (times, money, dates to words), then applies the rules in this file.
 * 3. In the Speech Markdown mode, SpeechMarkdownConverter runs instead of ttsSanitizeText.
 *    The two modes do not chain.
 */

private val RX_EMOJI = Regex("[\\p{So}\\x{1F000}-\\x{1FAFF}\\x{2600}-\\x{27BF}]")
private val RX_FENCE = Regex("```[\\s\\S]*?```")
private val RX_INLINE_CODE = Regex("`([^`]+)`")
private val RX_BOLD = Regex("\\*\\*([^*]+)\\*\\*")
private val RX_STARS = Regex("\\*+")
private val RX_DUNDER = Regex("__([^_]+)__")
private val RX_BULLET = Regex("(?m)^\\s*[-*+]\\s+")
private val RX_HEADING = Regex("(?m)^\\s*#{1,6}\\s*")
private val RX_MD_LINK = Regex("\\[(.*?)\\]\\((.*?)\\)")
private val RX_ARROWS = Regex("-->|<--|←→|\\n\\s*→|\\n\\s*←|->|<-")
private val RX_TABLE_DIVIDER = Regex("(?m)^\\s*\\|?(?:\\s*:?-{3,}:?\\s*\\|)+\\s*$")
private val RX_TABLE_ROW = Regex("(?m)^[^\\n]*\\|[^\\n]*$")
private val RX_PIPES = Regex("(?m)\\s*\\|\\s*")
private val RX_DASH_RUN = Regex("(?m)-{2,}")
private val RX_LONG_DASHES = Regex("(?m)[\u2012\u2013\u2014\u2015]{1,}")
private val RX_UNDERSCORE_JOIN = Regex("(?<=\\b\\w)_(?=\\w\\b)")
private val RX_HYPHEN_JOIN = Regex("(?<=\\b\\w)-(?=\\w\\b)")
private val RX_FILE_NAME = Regex("\\b([A-Za-z0-9_\\-]+)\\.([A-Za-z0-9]{1,6})\\b")
private val RX_DRIVE_PATH = Regex("(?i)\\b([A-Za-z]+):\\\\?[/\\\\]([^\\s]+)")
private val RX_CLOCK_HYPHEN = Regex("(?<!(?i:twenty|thirty|forty|fifty))-")
private val RX_QUOTE_BY_STOP = Regex("""(\w)(?:["”’']+\.|\.["”’']+)(?=\s|$)""")
private val RX_PARAGRAPH_STOP = Regex("""(\w)\.\s*\n\s*\n""")
private val RX_END_STOP = Regex("""(\w)\.\s*$""")
private val RX_APOSTROPHE_EDGE = Regex("(?<![A-Za-z])'|'(?![A-Za-z])")
private val RX_MID_DOT = Regex("""\.(?=[\w%]|$)""")
private val RX_COMMA_PAUSE = Regex("(?<!\\d),|,(?!\\d)")
private val RX_LONE_DOT = Regex("(?<=[/ ])\\.(?=[/ ])")
private val RX_SPACES = Regex("\\s+")
private val RX_URL_MD_LINK = Regex("\\[([^\\]]*)\\]\\([^)]*\\)")
private val RX_URL_BARE = Regex("(?i)<?\\b(?:https?://|www\\.)[^\\s<>()]*[^\\s<>().,;:!?'\"]>?")
private val RX_URL_DOMAIN_PATH = Regex("(?i)\\b[a-z0-9-]+(?:\\.[a-z0-9-]+)*\\.(?:com|org|net|io|ai|gov|edu|dev|app|co|us|uk)/(?:[^\\s<>()]*[^\\s<>().,;:!?'\"])?")
private val RX_EMPTY_PARENS = Regex("\\(\\s*\\)")
private val RX_SPACE_BEFORE_PUNCT = Regex("[ \\t]+([.,;:])")
private val RX_SPACE_RUN = Regex("[ \\t]{2,}")
private val RX_DIGIT_ID = Regex("(?<![\\d$.,])\\d{4,}(?![\\d]|[.,]\\d)")

/**
 * Package-level TTS text sanitizer implementing the Custom Rules pipeline.
 * Public — called by both AndroidTtsEngine (instance) and AndroidTtsEngine.sanitizeForTts() (companion).
 * Exposed so SettingsActivity and other non-AndroidTtsEngine callers can preview the sanitization.
 */
fun ttsSanitizeText(input: String, use24h: Boolean = false): String {
    if (input.isBlank()) {
        return input
    }
    // Times, dates, decimals, ranges, money and temperatures become words first: the generic
    // rules below would otherwise turn ":", "/" and "." into spaces (SpeechNormalizer).
    var text = SpeechNormalizer.normalize(input, use24h)

    // Remove emoji and pictographic symbols entirely. Hearing emoji names aloud
    // is almost never desirable in voice-mode responses.
    text = text.replace(RX_EMOJI, " ")

    // Strip markdown fences and emphasis before symbol expansion so "**bold**"
    // becomes "bold" instead of "star star bold star star".
    text = text.replace(RX_FENCE, " code block omitted ")
    text = text.replace(RX_INLINE_CODE, "$1")
    text = text.replace(RX_BOLD, "$1")
    text = text.replace(RX_STARS, " ")
    text = text.replace(RX_DUNDER, "$1")
    text = text.replace(RX_BULLET, "")
    text = text.replace(RX_HEADING, "")
    text = text.replace(RX_MD_LINK) { match ->
        val label = match.groupValues[1].trim()
        val target = match.groupValues[2].trim()
        if (label.isNotBlank()) label else target
    }

    // Rule D: arrow sequences. Before the divider rule below, which would eat the dashes of "-->" and leave a bare ">".
    text = text.replace(RX_ARROWS, " to ")

    // Flatten table-like formatting and divider rows.
    text = text.replace(RX_TABLE_DIVIDER, " ")
    // Strip commas inside table rows (between pipe chars) before pipes are removed.
    text = text.replace(RX_TABLE_ROW) { row -> row.value.replace(",", "") }
    text = text.replace(RX_PIPES, " ")
    text = text.replace(RX_DASH_RUN, " ")
    text = text.replace(RX_LONG_DASHES, " ")

    // Soften common code/path/file patterns before generic punctuation cleanup.
    text = text.replace(RX_UNDERSCORE_JOIN, " ")
    text = text.replace(RX_HYPHEN_JOIN, " ")
    text = text.replace(RX_FILE_NAME) { match ->
        "${match.groupValues[1]} ${match.groupValues[2]}"
    }
    text = text.replace(RX_DRIVE_PATH) { match ->
        "${match.groupValues[1]} path ${match.groupValues[2]}"
    }

    text = spellOutDigitIds(text)

    // Rule A: phonetic equivalents (char-by-char)
    text = text.replace("+", " plus ")
    text = text.replace("&", " and ")
    text = text.replace("%", " percent ")
    text = text.replace("#", " number ")
    text = text.replace("@", " at ")
    text = text.replace("^", " ")
    text = text.replace("$", " dollar ")
    text = text.replace("=", " is ")

    // Rule B: replace with space (prevents accidental word joining)
    text = text.replace("/", " ")
    text = text.replace("\\", " ")
    // A spelled-out clock time ("eighteen forty-four") keeps its hyphen so the engine says it as one number.
    text = text.replace(RX_CLOCK_HYPHEN, " ")
    text = text.replace(">", " ")
    text = text.replace("<", " ")
    text = text.replace(":", " ")

    // A closing quote next to the full stop (He said "stop". or "stop.") must not hide the stop from the rules below.
    text = text.replace(RX_QUOTE_BY_STOP, "$1.")

    // Preserve sentence-ending punctuation as TTS pause markers BEFORE stripping.
    // "word. \n\n" → "word. <pause>" (paragraph break)
    // "word. " followed by more text → "word. " (keep period for natural TTS phrasing)
    text = text.replace(RX_PARAGRAPH_STOP, "$1. <pause> ")
    // Also preserve period at end of input string
    text = text.replace(RX_END_STOP, "$1. ")

    // Rule C: remove entirely (remaining punctuation that doesn't aid TTS)
    text = text.replace("_", "")
    text = text.replace("\"", "")
    // Apostrophes inside a word stay ("we'll", "it's"): deleting them read "well" and "its".
    text = text.replace(RX_APOSTROPHE_EDGE, "")
    text = text.replace("`", "")
    text = text.replace("~", "")
    text = text.replace("!", "")
    // strip remaining periods mid-sentence, but preserve sentence endings (period + space/newline) and pause tags
    text = text.replace(RX_MID_DOT, "")
    // A comma between digits is a thousands separator ("1,187"), not a pause.
    text = text.replace(RX_COMMA_PAUSE, ". ")

    // Rule E: a lone dot between spaces is spoken "dot" (every URL and path separator is already gone by here)
    text = text.replace(RX_LONE_DOT, " dot ")

    // Final whitespace cleanup
    text = text.replace(RX_SPACES, " ").trim()

    return text
}

/**
 * Links are dropped from speech in every mode: read out, a URL is a string of letters and
 * "slash" that nobody can follow by ear, least of all while driving. A
 * markdown link keeps its label; a bare link goes.
 */
fun stripUrls(text: String): String {
    var t = text.replace(RX_URL_MD_LINK) { it.groupValues[1] }
    t = t.replace(RX_URL_BARE, " ")
    t = t.replace(RX_URL_DOMAIN_PATH, " ")
    t = t.replace(RX_EMPTY_PARENS, " ").replace(RX_SPACE_BEFORE_PUNCT, "$1")
    return t.replace(RX_SPACE_RUN, " ").trim()
}

/**
 * Reads bare 4+ digit numbers as single digits: "77001" becomes "7 7 0 0 1".
 * WHY: ZIPs and house numbers read as "seventy-seven
 * thousand and one" are hard to follow: digits without a comma are identifiers, read them as digits;
 * commas mean a real quantity. Money ($), decimals, comma-grouped numbers and years
 * (1900-2099) are left for the engine to read normally.
 */
internal fun spellOutDigitIds(text: String): String =
    text.replace(RX_DIGIT_ID) { m ->
        val v = m.value
        if (v.length == 4 && (v.startsWith("19") || v.startsWith("20"))) v
        else v.toCharArray().joinToString(" ")
    }

/** Sentences queued before TTS init finished, joined in the order they arrived. */
internal fun joinPending(existing: String?, text: String): String =
    listOfNotNull(existing?.takeIf { it.isNotBlank() }, text).joinToString(" ")
