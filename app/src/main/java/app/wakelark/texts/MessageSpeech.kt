package app.wakelark.texts

/**
 * How an incoming message sounds when it is read out. Pure Kotlin, so the patterns are a table
 * with unit tests; the notification plumbing is in [MessageListener].
 *
 *  - A reaction ("Reacted 👍 to “see you at six”") is one line, "<full name> reacted with a
 *    thumbs up to <the text, when short>", spoken without the "Read it?" question.
 *  - Emoji are said by their common names before the speech sanitizer, which deletes them.
 *    Emoji with no name in the table are dropped, and a text that was only such emoji says
 *    "an emoji" instead of nothing.
 *  - A link is "a link". A photo, video or voice message attachment is named.
 *
 * Names are the full contact name, always, as the notification gives it.
 */
object MessageSpeech {

    /** A reaction found in a notification: the emoji names it carries and the message it was about, when quoted. */
    data class Reaction(val what: String, val quoted: String?)

    /** Quoted text up to this many words is read back with the reaction; longer is left out. */
    const val MAX_QUOTED_WORDS = 8

    private const val QUOTE_OPEN = "[\"“„‘']"
    private const val QUOTE_CLOSE = "[\"”“’']"

    /** The emoji ranges, shared with [ReactionShape], which checks this file's matching against real notifications. */
    internal const val EMOJI_CLASS = "\\p{So}\\x{1F000}-\\x{1FAFF}\\x{2600}-\\x{27BF}"
    internal const val EMOJI_JOINERS = "\\x{FE0F}\\x{200D}\\x{1F3FB}-\\x{1F3FF}"

    private fun emojiRun() = "((?:[$EMOJI_CLASS$EMOJI_JOINERS]+\\s?)+)"

    /**
     * The reaction forms seen in messaging notifications. Each row: a pattern and what its
     * groups hold. Keep adding rows from real captures (codepoints only in the log, never text);
     * a body that matches none is an ordinary message and reads as before.
     */
    private class Form(val re: Regex, val emoji: Int, val verb: Int, val quoted: Int)

    private val FORMS = listOf(
        // "Reacted 👍 to “see you at six”", "Reacted with 👍 to: see you", "reacted 👍"
        Form(Regex("^reacted\\s+(?:with\\s+)?${emojiRun()}(?:\\s*to:?\\s*(?:$QUOTE_OPEN)?(.*?)(?:$QUOTE_CLOSE)?)?\\s*$", RegexOption.IGNORE_CASE), 1, 0, 2),
        // Seen on the phone 2026-10-30 (Messages, shape "<1 word> E <1 word> to “<12 words>”"): two
        // words around the emoji, then "to" and a quoted text. The words are not logged, so the row
        // only needs the emoji and the quote; an ordinary text rarely ends in a quoted "to “…”".
        Form(Regex("^\\S+\\s+${emojiRun()}\\s*\\S+\\s+to:?\\s*(?:$QUOTE_OPEN)(.*?)(?:$QUOTE_CLOSE)\\s*$", RegexOption.IGNORE_CASE), 1, 0, 2),
        // "👍 to “see you at six”"
        Form(Regex("^${emojiRun()}\\s*to:?\\s*(?:$QUOTE_OPEN)(.*?)(?:$QUOTE_CLOSE)\\s*$", RegexOption.IGNORE_CASE), 1, 0, 2),
        // Text-message tapbacks: Liked “…”, Loved “…”, Laughed at “…”
        Form(Regex("^(liked|loved|disliked|laughed at|emphasized|questioned)\\s+(?:$QUOTE_OPEN)(.*?)(?:$QUOTE_CLOSE)\\s*$", RegexOption.IGNORE_CASE), 0, 1, 2),
    )

    private val TAPBACK = mapOf(
        "liked" to "a thumbs up", "loved" to "a heart", "disliked" to "a thumbs down",
        "laughed at" to "a laugh", "emphasized" to "an exclamation mark", "questioned" to "a question mark",
    )

    fun reaction(body: String): Reaction? {
        val text = body.trim()
        if (text.isEmpty()) return null
        for (f in FORMS) {
            val m = f.re.matchEntire(text) ?: continue
            val what = if (f.verb > 0) TAPBACK[m.groupValues[f.verb].lowercase()] else spokenEmoji(m.groupValues[f.emoji])
            if (what.isNullOrBlank()) continue
            val q = m.groupValues.getOrNull(f.quoted)?.trim()?.trimEnd('.', ' ')?.ifBlank { null }
            return Reaction(what, q)
        }
        return null
    }

    /** "Alex Morgan reacted with a thumbs up to see you at six." Null when [body] is not a reaction. */
    fun reactionLine(sender: String, body: String): String? {
        val r = reaction(body) ?: return null
        val quoted = r.quoted?.takeIf { it.split(Regex("\\s+")).size <= MAX_QUOTED_WORDS }
        val who = sender.ifBlank { "Someone" }
        return "$who reacted with ${r.what}" + (quoted?.let { " to \"$it\"" } ?: "") + "."
    }

    // -- emoji --------------------------------------------------------------

    /** Common emoji by their short CLDR names. A glyph not listed here is dropped when read aloud. */
    val EMOJI_NAMES: Map<String, String> = linkedMapOf(
        "👍" to "thumbs up", "👎" to "thumbs down", "❤" to "heart", "💖" to "sparkling heart",
        "💕" to "two hearts", "💙" to "blue heart", "💚" to "green heart", "💜" to "purple heart",
        "🖤" to "black heart", "🤍" to "white heart", "🧡" to "orange heart", "💛" to "yellow heart",
        "😂" to "face with tears of joy", "🤣" to "rolling on the floor laughing", "😀" to "grinning face",
        "😃" to "grinning face with big eyes", "😄" to "grinning face with smiling eyes", "😁" to "beaming face",
        "😆" to "grinning squinting face", "😅" to "grinning face with sweat", "🙂" to "slightly smiling face",
        "☺" to "smiling face", "😊" to "smiling face with smiling eyes", "😉" to "winking face",
        "😍" to "heart eyes", "😘" to "face blowing a kiss", "😗" to "kissing face", "😎" to "smiling face with sunglasses",
        "🤔" to "thinking face", "😐" to "neutral face", "😑" to "expressionless face", "🙄" to "face with rolling eyes",
        "😏" to "smirking face", "😢" to "crying face", "😭" to "loudly crying face", "😞" to "disappointed face",
        "😔" to "pensive face", "🙁" to "slightly frowning face", "☹" to "frowning face", "😠" to "angry face",
        "😡" to "enraged face", "😮" to "face with open mouth", "😲" to "astonished face", "😱" to "face screaming in fear",
        "😳" to "flushed face", "😴" to "sleeping face", "😫" to "tired face", "🥺" to "pleading face",
        "🥰" to "smiling face with hearts", "🥳" to "partying face", "🤯" to "exploding head", "🤦" to "person facepalming",
        "🤷" to "person shrugging", "🙏" to "folded hands", "👏" to "clapping hands", "🙌" to "raising hands",
        "👌" to "OK hand", "✌" to "victory hand", "🤞" to "crossed fingers", "👋" to "waving hand", "💪" to "flexed biceps",
        "🤝" to "handshake", "👀" to "eyes", "🔥" to "fire", "💯" to "hundred points", "✨" to "sparkles",
        "🎉" to "party popper", "🎊" to "confetti ball", "🎂" to "birthday cake", "✅" to "check mark button",
        "✔" to "check mark", "❌" to "cross mark", "❗" to "exclamation mark", "❓" to "question mark", "‼" to "double exclamation mark",
        "⭐" to "star", "☀" to "sun", "🌞" to "sun with face", "🌙" to "crescent moon", "☔" to "umbrella with rain drops",
        "🍻" to "clinking beer mugs", "🍺" to "beer mug", "☕" to "hot beverage", "🍕" to "pizza", "🍔" to "hamburger",
        "🚗" to "automobile", "🚙" to "sport utility vehicle", "✈" to "airplane", "🏠" to "house", "💩" to "pile of poo",
        "🐶" to "dog face", "🐱" to "cat face", "😈" to "smiling face with horns", "💀" to "skull", "🤪" to "zany face",
    )

    private val MODIFIERS = Regex("[\\x{1F3FB}-\\x{1F3FF}\\x{FE0F}\\x{FE0E}\\x{200D}]")
    private val ANY_EMOJI = Regex("[$EMOJI_CLASS]")
    private val NAMES_LONGEST_FIRST = EMOJI_NAMES.entries.sortedByDescending { it.key.length }

    /** Walks [text] without its modifiers: each known emoji reaches [onName] (longest name first), every other character [onOther]. */
    private fun scan(text: String, onName: (String) -> Unit, onOther: (String) -> Unit) {
        val clean = MODIFIERS.replace(text, "")
        var i = 0
        while (i < clean.length) {
            val hit = NAMES_LONGEST_FIRST.firstOrNull { clean.startsWith(it.key, i) }
            if (hit != null) {
                onName(hit.value)
                i += hit.key.length
                continue
            }
            val len = Character.charCount(clean.codePointAt(i))
            onOther(clean.substring(i, i + len))
            i += len
        }
    }

    /** The names of the known emoji in [glyphs], joined: "thumbs up" or "thumbs up and heart". Null when none is known. */
    fun spokenEmoji(glyphs: String): String? {
        val names = mutableListOf<String>()
        scan(glyphs, { if (names.lastOrNull() != it) names += it }, { })
        return when (names.size) {
            0 -> null
            1 -> "a ${names[0]}"
            else -> "a " + names.dropLast(1).joinToString(", ") + " and " + names.last()
        }
    }

    /** [text] with every known emoji replaced by its name and the rest dropped. */
    fun emojiToNames(text: String): String {
        val out = StringBuilder()
        scan(text, { out.append(' ').append(it).append(' ') }, { if (!ANY_EMOJI.matches(it)) out.append(it) })
        return out.toString().replace(Regex("[ \\t]{2,}"), " ").trim()
    }

    // -- links and attachments ----------------------------------------------

    private val URL_RE = Regex("(?i)<?\\b(?:https?://|www\\.)[^\\s<>()]*[^\\s<>().,;:!?'\"]>?|\\b[a-z0-9-]+(?:\\.[a-z0-9-]+)*\\.(?:com|org|net|io|ai|gov|edu|dev|app|co|us|uk)/(?:[^\\s<>()]*[^\\s<>().,;:!?'\"])?")

    /** An email address, and a phone number written with separators, a leading plus or brackets (ten bare digits may be an order number). */
    private val EMAIL_RE = Regex("(?i)\\b[a-z0-9._%+-]+@[a-z0-9-]+(?:\\.[a-z0-9-]+)*\\.[a-z]{2,}\\b")
    private val PHONE_RE = Regex("(?<![\\w.])(?:\\+\\d{1,3}[\\s.-]?)?(?:\\(\\d{3}\\)\\s?|\\d{3}[\\s.-])\\d{3}[\\s.-]\\d{4}(?![\\w])|(?<![\\w.])\\+\\d{10,14}(?![\\w])")

    /** Whole-body attachment placeholders, as the common apps put them in a notification. */
    private val ATTACHMENTS = listOf(
        Regex("^(?:\\p{So}\\uFE0F?\\s*)?(?:photo|picture|image|sent (?:a |an )?(?:photo|picture|image))$", RegexOption.IGNORE_CASE) to "a photo",
        Regex("^(?:\\p{So}\\uFE0F?\\s*)?(?:video|sent (?:a |an )?video)$", RegexOption.IGNORE_CASE) to "a video",
        Regex("^(?:\\p{So}\\uFE0F?\\s*)?(?:voice message|audio|voice note|audio message)(?:\\s*\\(?[\\d:]+\\)?)?$", RegexOption.IGNORE_CASE) to "a voice message",
        Regex("^(?:\\p{So}\\uFE0F?\\s*)?(?:gif|animated gif)$", RegexOption.IGNORE_CASE) to "a GIF",
        Regex("^(?:\\p{So}\\uFE0F?\\s*)?sticker$", RegexOption.IGNORE_CASE) to "a sticker",
    )

    /**
     * The body as it is read out: attachment placeholders named, links replaced by "a link",
     * emoji by their names. The speech sanitizer runs after this and handles the rest.
     */
    fun speakable(body: String): String {
        val trimmed = body.trim()
        ATTACHMENTS.firstOrNull { (re, _) -> re.matches(trimmed) }?.let { return it.second }
        // An email address or phone number read digit by digit is noise by ear (MSG-6); the chat still shows it.
        val noDetails = PHONE_RE.replace(EMAIL_RE.replace(trimmed, " an email address "), " a phone number ")
        val withLinks = URL_RE.replace(noDetails, " a link ").replace(Regex("[ \\t]{2,}"), " ").trim()
        val named = emojiToNames(withLinks)
        if (named.isBlank() && withLinks.isNotBlank()) return "an emoji"
        return named
    }
}
