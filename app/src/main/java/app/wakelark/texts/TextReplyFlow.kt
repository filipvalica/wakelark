package app.wakelark.texts

import app.wakelark.util.SpokenText

/**
 * Hands-free text replies, decided entirely on the phone: replies go out word for word, and
 * the model never decides what is sent. Message content reaches the server only when the
 * user turns on sharing (InboxReport, off by default). The flow, as the user laid it out:
 *
 *   "Message from Alex. Read it?"  -> yes / read     -> "<message>. Reply?"
 *                                  -> no / silence  -> cancelled tone
 *   "Reply?"                       -> "reply <words>" or "yes <words>" -> "To Alex: <words>. Send it?"
 *                                  -> yes alone     -> "What should I say to Alex?"
 *   "To Alex: <words>. Send it?"   -> plain yes ([CONFIRM_YES]) -> [commit] sends and says "Sent."; anything else cancels.
 *                                     With requireYes off (opt-in): "<words>. Sending to Alex.", 3 s with the mic open,
 *                                     then [commit]; cancel / no / wait stops it.
 *
 * Anything that is not part of the flow is handed back to the normal the assistant conversation
 * ([Step.NotMine]). Pure Kotlin on purpose: the notification plumbing lives in
 * [MessageListener], and this class is the part that must never send something the user did
 * not hear read back, so it is the part with unit tests.
 */
class TextReplyFlow(
    /**
     * What happened to each message, for the opt-in report to the assistant (InboxReport).
     * Without it a "read it" that got a yes and then read nothing would leave no trace;
     * the assistant can only check what it is told.
     */
    private val onOutcome: (IncomingText, Outcome) -> Unit = { _, _ -> },
    /**
     * True (the default): after the read-back a reply waits for a spoken yes ("Send it?").
     * False is the opt-in, less safe mode of the earlier versions: it goes after a short
     * countdown with the mic open.
     */
    private val requireYes: () -> Boolean = { true },
    /** A message from a muted conversation (MessageMute) is kept for "read my texts" but never queued to be announced. */
    private val isMuted: (IncomingText) -> Boolean = { false },
    /** Last, so the flow is still built as `TextReplyFlow { t, body -> ... }`. */
    private val send: (IncomingText, String) -> Boolean,
) {

    data class IncomingText(
        val key: String,
        val app: String,
        val sender: String,
        val body: String,
        val group: String? = null,
        /** When the sender sent it (MessagingStyle), 0 when the app did not say. */
        val sentAt: Long = 0L,
    )

    /** Names sent to the server as they are: the bridge maps them to words (INBOX_STATUS). */
    enum class Outcome(val wire: String) {
        ANNOUNCED("announced"), READ("read"), REPLIED("replied"), REPLY_FAILED("reply_failed"),
        SKIPPED("skipped"), REPLACED("replaced"), DROPPED("dropped"),
    }

    sealed class Step {
        /** Speak this, then keep listening for the answer. */
        data class Say(val text: String) : Step()
        /** Speak this, then listen [COUNTDOWN_MS]; with nothing said, call [commit]. */
        data class Countdown(val text: String) : Step()
        /** Stopped: play the cancelled tone, nothing sent. */
        object Cancelled : Step()
        /** Not about texts: send the utterance to the assistant as usual. */
        object NotMine : Step()
    }

    /** [GIST]: a long message is on offer, "Read it, or just the gist?". */
    enum class State { IDLE, OFFERED, GIST, READ, DICTATING, SENDING }

    var state = State.IDLE
        private set
    private var active: IncomingText? = null
    private var draft = ""
    /** The reply read back is waiting for a spoken yes (not the timed countdown). */
    private var confirming = false
    /** The long message the reader has already chosen how to hear, and whether in full. */
    private var chosen: Pair<IncomingText, Boolean>? = null

    /** The line just handed out by [announceNext] was a reaction: nothing to answer, the conversation can end after it. */
    var announcedReaction = false
        private set
    /** The line just handed out by [handle] contains the text of a message (the chat may hide it). */
    var lastSayHasBody = false
        private set
    /** The reply was just sent: "Sent." ends the conversation instead of reopening the mic. */
    var sentJustNow = false
        private set

    /** Unread messages, oldest first; the newest is offered first. Announced ones move to [recent] for "reply to <name>". */
    private val unread = ArrayDeque<IncomingText>()
    private val recent = ArrayDeque<IncomingText>()
    /**
     * Unread messages set aside when one was declined or the user moved on: no longer announced one per
     * turn, still there for "read my texts" and "reply to <name>". Otherwise texts that pile up are
     * offered one after another, every turn, after each "no", which sounds like the same text coming back.
     */
    private val later = ArrayDeque<IncomingText>()

    val hasUnread: Boolean get() = unread.isNotEmpty()

    /** Ids (InboxReport.id) of messages already surfaced by [announceNext] or "read my texts", oldest dropped first. */
    private val announcedIds = LinkedHashSet<String>()

    /**
     * Same id as one already heard. A message with no send time of its own (sentAt 0) could be a real repeat
     * ("ok", then "ok"), so only a message the app timestamped counts (the listener's own seen-list covers the rest).
     */
    private fun alreadySurfaced(t: IncomingText): Boolean = t.sentAt != 0L && InboxReport.id(t) in announcedIds

    /**
     * "No", "stop" or "not now" while a message is being announced or read: stopped at once, nothing more
     * of it is said, and the older unread ones are set aside like a declined message. True when this
     * stopped something; false when no message flow was open or the words were something else.
     */
    fun interrupt(said: String): Boolean {
        if (state != State.OFFERED && state != State.GIST && state != State.READ) return false
        if (!AnnounceStop.isStop(said)) return false
        decline()
        return true
    }

    /** Mute started: unread messages are set aside so none is announced when it ends (still there for "read my texts"). */
    fun setAside() = setAsideRest()

    /** A chat was just muted: its messages still waiting to be announced are set aside, like the rest after a decline. */
    fun setAsideMuted() {
        val muted = unread.filter(isMuted)
        unread.removeAll(muted.toSet())
        muted.forEach { later.addLast(it) }
    }

    /** The conversation last announced or read: what "this chat" means. Null before any. */
    fun lastConversation(): IncomingText? = recent.lastOrNull()

    /** Queue a new message. A newer message in the same conversation replaces the older one. */
    fun add(t: IncomingText) {
        // A message already announced or read is never queued again: the messaging app re-posts a
        // notification (an edit, a summary refresh) and the same text came round a second time.
        if (alreadySurfaced(t)) return
        if (isMuted(t)) {
            unread.removeAll { it.key == t.key }
            later.removeAll { it.key == t.key }
            later.addLast(t)
            while (later.size > MAX_QUEUE) onOutcome(later.removeFirst(), Outcome.DROPPED)
            return
        }
        unread.filter { it.key == t.key }.forEach { onOutcome(it, Outcome.REPLACED) }
        unread.removeAll { it.key == t.key }
        later.removeAll { it.key == t.key }
        unread.addLast(t)
        while (unread.size > MAX_QUEUE) onOutcome(unread.removeFirst(), Outcome.DROPPED)
    }

    /**
     * Settings "Clear message history": every message held in memory goes, read or not,
     * along with any half-finished reply.
     */
    fun clear() {
        announcedIds.clear()
        unspoken = null
        unread.clear()
        later.clear()
        recent.clear()
        reset()
    }

    /**
     * Who it is from and "Read it?", for the newest unread message, which becomes the one
     * being answered. Newest, because the announcement follows the message that just
     * arrived: oldest-first named a Telegram message left from a minute before when a text
     * from family had just come in.
     */
    fun announceNext(): String? {
        val t = unread.removeLastOrNull() ?: return null
        reasked = false
        lastSayHasBody = false
        sentJustNow = false
        remember(t)
        // A reaction is one line and needs no answer: no "Read it?", no "Reply?".
        reactionLine(t)?.let { line ->
            announcedReaction = true
            active = null
            state = State.IDLE
            unspoken = t to Outcome.READ
            return line
        }
        announcedReaction = false
        active = t
        state = State.OFFERED
        unspoken = t to Outcome.ANNOUNCED
        val more = if (unread.isEmpty()) "" else " You have ${unread.size} more."
        return "${who(t)}.$more Read it?"
    }

    /**
     * The message, a pause, then "Reply?". Spoken as separate pieces: read as one stream the
     * message ran into the question and the user could not tell where it ended.
     */
    private fun read(t: IncomingText): Step {
        val text = MessageSpeech.speakable(t.body)
        // Up to 40 words are read as they are; longer ones ask first (MSG-2).
        if (wordCount(text) > MAX_SPOKEN_WORDS && chosen?.first != t) {
            state = State.GIST
            active = t
            return Step.Say(GIST_QUESTION)
        }
        return readBody(t, text, full = chosen?.takeIf { it.first == t }?.second ?: false)
    }

    private fun readBody(t: IncomingText, text: String, full: Boolean): Step {
        state = State.READ
        unspoken = t to Outcome.READ
        lastSayHasBody = true
        val spoken = when {
            wordCount(text) <= MAX_SPOKEN_WORDS -> shorten(text)
            full -> capWords(text, FULL_READ_WORDS)
            else -> gist(text)
        }
        return Step.Say("$spoken.${PAUSE}Reply?")
    }

    private fun reactionLine(t: IncomingText): String? =
        MessageSpeech.reactionLine(if (t.group != null) "${t.sender} in ${t.group}" else t.sender, t.body)

    private fun gistAnswer(said: String): Step {
        val t = active ?: return Step.NotMine.also { reset() }
        val text = MessageSpeech.speakable(t.body)
        if (GIST_WORD.containsMatchIn(said)) { chosen = t to false; return readBody(t, text, full = false) }
        if (isNo(said)) { reset(); return Step.Cancelled }
        if (READ_FULL.containsMatchIn(said) || isYes(said)) { chosen = t to true; return readBody(t, text, full = true) }
        if (REPEAT_OFFERED.matches(said)) return Step.Say(GIST_QUESTION)
        // He moved on to something else.
        reset()
        return Step.NotMine
    }

    /**
     * ANNOUNCED or READ for the line just handed out, held until it has been heard. Reported
     * when the line was handed out, a barge-in, a TTS failure or the call gate cutting it off
     * still told the server "read aloud", the case this report exists to catch.
     */
    private var unspoken: Pair<IncomingText, Outcome>? = null

    /**
     * The phone finished speaking. [completed]: it played to its end (not stopped, no error);
     * only then is the held ANNOUNCED or READ reported. Either way it is dropped.
     */
    fun spoken(completed: Boolean) {
        val u = unspoken ?: return
        unspoken = null
        if (completed) onOutcome(u.first, u.second)
    }

    /** The conversation ended: drop any half-finished reply, keep unread messages. */
    fun reset() {
        reasked = false
        state = State.IDLE
        active = null
        draft = ""
        confirming = false
        chosen = null
    }

    /**
     * The open question again, for when the user answered and the recognizer returned no words
     * (otherwise a spoken yes that comes back blank drops the message).
     * Once per question; plain silence still means no.
     */
    fun repeatQuestion(): String? {
        if (reasked) return null
        val q = when (state) {
            State.OFFERED -> "Read it?"
            State.GIST -> GIST_QUESTION
            State.SENDING -> if (confirming) "Send it?" else null
            State.READ -> "Reply?"
            State.DICTATING -> "What should I say to ${firstName(active)}?"
            else -> null
        } ?: return null
        reasked = true
        return "Sorry, I didn't catch that. $q"
    }
    private var reasked = false
    /** norm() of handle()'s classify text, for the current utterance. */
    private var classifyNorm = ""

    /** True while a question of the flow is waiting, so silence means no. */
    val awaitingAnswer: Boolean get() = state == State.OFFERED || state == State.GIST || state == State.READ || state == State.DICTATING ||
        (state == State.SENDING && confirming)

    /**
     * [classify]: the utterance with a renamed assistant's name swapped for "isaac"
     * (AssistantName.forParsing), used only to recognise "read my texts" and a question or
     * command at "Reply?". The reply body always comes from [utterance], word for word.
     * Without it, with the name Max, "Max, what time is it" at "Reply?" would be taken as
     * the reply, while "Isaac, what time is it" never is.
     */
    fun handle(utterance: String, classify: String = utterance): Step {
        reasked = false
        lastSayHasBody = false
        sentJustNow = false
        val said = norm(utterance)
        classifyNorm = norm(classify)
        return when (state) {
            State.IDLE -> idle(said, utterance)
            State.OFFERED -> offered(said, utterance)
            State.GIST -> gistAnswer(said)
            State.READ -> replying(said, utterance)
            State.DICTATING -> dictating(said, utterance)
            State.SENDING -> sending(said, utterance)
        }
    }

    /** Silence after a question: same as "no". */
    fun silence(): Step {
        if (!awaitingAnswer) return Step.NotMine
        if (state == State.OFFERED) active?.let { onOutcome(it, Outcome.SKIPPED) }
        reset()
        return Step.Cancelled
    }

    /** The 3 s ran out with nothing said: send the draft. */
    fun commit(): Step {
        if (state != State.SENDING) return Step.NotMine
        val t = active ?: return Step.Say("I lost track of that message. Nothing was sent.").also { reset() }
        val ok = send(t, draft)
        onOutcome(t, if (ok) Outcome.REPLIED else Outcome.REPLY_FAILED)
        reset()
        sentJustNow = ok
        return Step.Say(if (ok) "Sent." else "I couldn't send that. The notification may have been cleared. Nothing was sent.")
    }

    private fun idle(said: String, raw: String): Step {
        // Only the explicit "last text" forms: "repeat that message" with no text on offer is
        // more likely about the assistant's own reply, so it stays with the assistant.
        if (REPEAT_LAST.containsMatchIn(said)) {
            val t = recent.lastOrNull() ?: return Step.NotMine
            active = t
            return read(t)
        }
        if (REPLY_LAST.containsMatchIn(said)) {
            val t = recent.lastOrNull() ?: return Step.NotMine
            active = t
            return dictate()
        }
        if (READ_TEXTS.containsMatchIn(said) || READ_TEXTS.containsMatchIn(classifyNorm)) {
            val t = unread.removeLastOrNull() ?: later.removeLastOrNull() ?: return Step.Say("No new messages.")
            remember(t)
            reactionLine(t)?.let { line -> unspoken = t to Outcome.READ; return Step.Say(line) }
            active = t
            val r = read(t) as Step.Say
            return Step.Say("${who(t)}.$PAUSE${r.text}")
        }
        val m = REPLY_TO.find(said) ?: return Step.NotMine
        val name = m.groupValues[1]
        val target = recent.lastOrNull { norm(it.sender).startsWith(name) || name.startsWith(norm(it.sender).substringBefore(' ')) }
            ?: unread.lastOrNull { norm(it.sender).startsWith(name) }
            ?: later.lastOrNull { norm(it.sender).startsWith(name) }
            ?: return Step.NotMine
        unread.remove(target)
        later.remove(target)
        remember(target)
        active = target
        val body = afterWords(raw, m.range.last + 1, said)
        return if (body.isBlank()) dictate() else countdown(body)
    }

    /** The message was declined or passed over: counted as skipped when it was still only offered, then the rest is set aside and the flow resets. */
    private fun decline() {
        if (state == State.OFFERED) active?.let { onOutcome(it, Outcome.SKIPPED) }
        setAsideRest()
        reset()
    }

    /** A message was declined: the older unread ones stop being announced turn after turn ([later]). */
    private fun setAsideRest() {
        while (unread.isNotEmpty()) later.addLast(unread.removeFirst())
        while (later.size > MAX_QUEUE) onOutcome(later.removeFirst(), Outcome.DROPPED)
    }

    private fun offered(said: String, raw: String): Step {
        val words = said.split(' ').size
        if (isNo(said)) {
            decline()
            // "No it's an automated message ... also note that it would be nice to use sentence
            // case" must not be answered "Okay." with the rest lost. A long
            // sentence that opens with "no" is meant for the assistant.
            return if (words > SHORT_ANSWER_WORDS) Step.NotMine else Step.Cancelled
        }
        // "say that again" must not become a reply that says "again".
        if (REPEAT_OFFERED.matches(said) || REPEAT_TEXT.containsMatchIn(said) || READ_IT.containsMatchIn(said)) {
            return active?.let { read(it) } ?: Step.NotMine.also { reset() }
        }
        // A reply straight away, without hearing it read: "reply on my way".
        LEAD_IN.find(said)?.let { m ->
            val body = afterWords(raw, m.range.last + 1, said)
            if (body.isNotBlank()) return countdown(body)
        }
        if (isYes(said)) return active?.let { read(it) } ?: Step.NotMine.also { reset() }
        // He moved on to something else: stop offering, let the assistant handle it.
        decline()
        return Step.NotMine
    }

    private fun replying(said: String, raw: String): Step {
        val words = said.split(' ').size
        // "Can you replay that message again" is handled here: the assistant never sees texts,
        // so the message would be lost.
        if (REPEAT_TEXT.containsMatchIn(said) || REPEAT_OFFERED.matches(said)) {
            active?.let { return read(it) }
        }
        if (isNo(said)) {
            reset()
            return if (words > SHORT_ANSWER_WORDS) Step.NotMine else Step.Cancelled
        }
        LEAD_IN.find(said)?.let { m ->
            val body = afterWords(raw, m.range.last + 1, said)
            return if (body.isBlank()) dictate() else countdown(body)
        }
        if (!isYes(said) && words <= REPLY_MAX_WORDS && !NOT_A_REPLY.containsMatchIn(said) && !NOT_A_REPLY.containsMatchIn(classifyNorm)) {
            // At "Reply?" a short sentence is the reply: "great thank you" went to the
            // assistant, which answered "you're welcome". Questions and
            // commands still go to the assistant; the read-back and countdown catch a wrong guess.
            return countdown(raw.trim())
        }
        if (isYes(said)) {
            // "yeah I'll be there in ten": the words after the yes are the reply. "Yes and
            // tell him ..." / "yes but say ...": the connector and lead-in are not part of it.
            val yes = YES_CONNECTOR.find(said) ?: YES.find(said)!!
            var body = afterWords(raw, yes.range.last + 1, said)
            LEAD_IN.find(norm(body))?.let { m -> body = afterWords(body, m.range.last + 1, norm(body)) }
            val filler = norm(body).split(' ').all { it.isEmpty() || it in YES_FILLER }
            return if (filler) dictate() else countdown(body)
        }
        reset()
        return Step.NotMine
    }

    private fun dictating(said: String, raw: String): Step {
        if (CANCEL.containsMatchIn(said) && said.split(' ').size <= 3) {
            reset()
            return Step.Cancelled
        }
        // Without this "respond with a thumbs up" goes out as those words. The lead-in
        // is an instruction, not part of the message.
        val m = LEAD_IN.find(said)
        val body = if (m != null) afterWords(raw, m.range.last + 1, said) else raw.trim()
        return countdown(body.ifBlank { raw.trim() })
    }

    private fun sending(said: String, raw: String): Step {
        // "Yes but make it seven", "yes and add see you there": the part after the
        // connector is a change, never a go-ahead.
        YES_CONNECTOR.find(said)?.let { m ->
            val change = afterWords(raw, m.range.last + 1, said)
            val changeSaid = norm(change)
            val lead = CHANGE.find(changeSaid) ?: LEAD_IN.find(changeSaid)
            val body = if (lead != null) afterWords(change, lead.range.last + 1, changeSaid) else ""
            if (body.isNotBlank()) return countdown(body)
            reset()
            return Step.Cancelled
        }
        val change = CHANGE.find(said)
        if (change != null) {
            val body = afterWords(raw, change.range.last + 1, said)
            return if (body.isBlank()) dictate() else countdown(body)
        }
        if (CHANGE_BARE.matches(said)) return dictate()
        // Waiting for the yes: only a plain, whole-utterance yes sends ("okay so anyway" does not).
        if (confirming) return if (CONFIRM_YES.matches(said)) commit() else { reset(); Step.Cancelled }
        // Only a bare "yes" / "send it" sends early: "okay so anyway" to a passenger must not.
        if ((isYes(said) || SEND_IT.containsMatchIn(said)) && !NEGATION.containsMatchIn(said) && said.split(' ').size <= 2) return commit()
        // Anything else said in the 3 s stops it: "cancel", "wait", "no", or a sentence that
        // means the user changed their mind. Sending something they were talking over is the bad outcome.
        reset()
        return Step.Cancelled
    }

    private fun dictate(): Step {
        state = State.DICTATING
        return Step.Say("What should I say to ${firstName(active)}?")
    }

    private fun countdown(body: String): Step {
        draft = formatDraft(body)
        state = State.SENDING
        confirming = requireYes()
        // Read back who and what, then ask: nothing goes without a spoken yes (CNF-2/3/4).
        if (confirming) return Step.Say("To ${active?.sender?.ifBlank { null } ?: "them"}: ${spoken(draft)}${PAUSE}Send it?")
        return Step.Countdown("${spoken(draft)}${PAUSE}Sending to ${firstName(active)}.")
    }

    /** The draft about to go, for the screen. Null when nothing is waiting. */
    val pendingDraft: String? get() = if (state == State.SENDING) draft else null

    private fun remember(t: IncomingText) {
        announcedIds.add(InboxReport.id(t))
        while (announcedIds.size > MAX_ANNOUNCED) announcedIds.remove(announcedIds.first())
        recent.removeAll { it.key == t.key }
        recent.addLast(t)
        while (recent.size > MAX_QUEUE) recent.removeFirst()
    }

    /** A spoken name and the emoji it becomes. [alone] names also work as a whole reply without "emoji". */
    data class Emoji(val glyph: String, val name: String, val pattern: String, val alone: Boolean)

    companion object {
        const val MAX_QUEUE = 10
        const val MAX_ANNOUNCED = 200
        /** Up to this many words, "no ..." at the offer is a decline; longer is a sentence for the assistant. */
        const val SHORT_ANSWER_WORDS = 4

        /**
         * Most-used emoji, said as "<name> emoji" anywhere in a reply ("on my way thumbs up
         * emoji"). The [Emoji.alone] ones also work as the whole reply ("reply thumbs up").
         * Single everyday words (fire, wow, kiss) need "emoji" so they stay words.
         * Shown in Settings under Texts; keep that list in step (settings_texts_emoji).
         */
        val EMOJI = listOf(
            Emoji("👍", "thumbs up", "thumbs?[ -]?up", true),
            Emoji("👎", "thumbs down", "thumbs?[ -]?down", true),
            Emoji("❤️", "heart", "(?:red |love )?heart", true),
            Emoji("😂", "laughing face", "(?:laughing|crying laughing|laugh crying|tears of joy)(?: face)?", true),
            Emoji("🙂", "smiley face", "(?:smiley|smiling|smile)(?: face)?", true),
            Emoji("😢", "sad face", "(?:sad|crying|frowny|frowning)(?: face)?", true),
            Emoji("😉", "winking face", "(?:wink|winky|winking)(?: face)?", true),
            Emoji("💯", "hundred", "(?:one )?(?:hundred|100)(?: percent| %)?", false),
            Emoji("🔥", "fire", "fire", false),
            Emoji("👏", "clapping hands", "clap(?:ping)?(?: hands)?", true),
            Emoji("🙏", "praying hands", "(?:pray(?:ing)?|thank you|folded)(?: hands)", true),
            Emoji("👌", "okay hand", "(?:ok|okay)(?: hand| sign)", true),
            Emoji("😘", "kiss", "(?:kiss(?:ing)?|blowing a kiss)(?: face)?", false),
            Emoji("😮", "wow", "(?:wow|surprised|shocked)(?: face)?", false),
        )
        private val EMOJI_INLINE = EMOJI.map { it to Regex("\\b(?:an? )?(?:${it.pattern})[ -]emojis?\\b", RegexOption.IGNORE_CASE) }
        // "a thumbs up", "the thumbs up", as in "respond to the thumbs up".
        private val EMOJI_ALONE = EMOJI.map { it to Regex("^(?:an? |the )?(?:${it.pattern})(?:[ -]emoji)?$", RegexOption.IGNORE_CASE) }

        /**
         * Dictation to a sendable text: emoji names to emoji, sentence case, "i" to "I",
         * and a closing full stop. The words are left as said; Google gives no punctuation
         * inside a sentence and guessing it would change what the user said.
         */
        fun formatDraft(body: String): String {
            val t = body.trim().trimEnd('.', ' ')
            EMOJI_ALONE.firstOrNull { (e, re) -> (e.alone || t.contains("emoji", true)) && re.matches(t) }?.let { return it.first.glyph }
            var s = t
            for ((e, re) in EMOJI_INLINE) s = re.replace(s, e.glyph)
            s = s.replace(Regex("\\bi\\b"), "I").replace(Regex("\\s+"), " ").trim()
            s = s.replaceFirstChar { it.uppercase() }
            if (s.isNotEmpty() && s.last() !in ".!?" && !endsWithEmoji(s)) s += "."
            return s
        }

        /** The draft as it should be read back: emoji spoken by name. */
        fun spoken(draft: String): String {
            var s = draft
            for (e in EMOJI) s = s.replace(e.glyph, " ${e.name} emoji ")
            s = s.replace(Regex("\\s+"), " ").replace(Regex(" ([.!?])"), "$1").trim()
            return if (s.isNotEmpty() && s.last() !in ".!?") "$s." else s
        }

        private fun endsWithEmoji(s: String) = EMOJI.any { s.endsWith(it.glyph) }
        /** A message up to this long is read as it is; a longer one asks "Read it, or just the gist?". */
        const val MAX_SPOKEN_WORDS = 40
        /** The gist is the first sentence, at most this many words. */
        const val GIST_WORDS = 25
        /** Even a message read in full stops here. */
        const val FULL_READ_WORDS = 250
        const val GIST_QUESTION = "Read it, or just the gist?"
        /** Splits an announcement into pieces spoken with a short silence between (AndroidTtsEngine). */
        const val PAUSE = "\u2029"

        /** The announcement as shown in the chat. */
        fun shown(say: String) = say.replace(PAUSE, " ")

        private val READ_TEXTS = Regex("^(?:hey isaac )?(?:read (?:me )?(?:my |the )?(?:new |last )?(?:texts?|messages?)|any (?:new )?(?:texts?|messages?)|(?:do i have|did i get) any (?:new )?(?:texts?|messages?))")
        /** "Replay that message", "read the last text again": the most recent message, offered again. */
        private val REPEAT_TEXT = Regex("\\b(?:replay|repeat|reread|restate|read back) (?:that|the|the last|his|her|their|my last) (?:text message|message|text)\\b|\\b(?:read|say) (?:that|the|the last|his|her|their) (?:message|text) again\\b|\\bwhat did (?:that|the) (?:message|text) say\\b")
        /** With nothing on offer: "replay the last message", "read me my last text again". */
        private val REPEAT_LAST = Regex("\\b(?:replay|repeat|reread|restate|read back|read)(?: me)? (?:the|my|that) last (?:text message|message|text)\\b")
        /** "Can you still respond to the last message": handled here, as the assistant never sees texts. */
        private val REPLY_LAST = Regex("\\b(?:reply|respond|answer)(?: back)? to (?:the|my|that) (?:last )?(?:text message|message|text)\\b")
        /** While a message is on offer, "repeat that", "say that again", "what did he say". */
        private val REPEAT_OFFERED = Regex("^(?:can you |could you |please )?(?:repeat that|repeat it|say that again|say it again|replay that|replay it|read it again|read that again|come again|what did (?:he|she|they) say|what was that|sorry what)(?: again)?(?: please)?$")
        private val REPLY_TO = Regex("^(?:reply|respond|text|message|answer) (?:back )?to ([a-z]+)")
        /** "Reply", "just say", "yes tell him", "can you respond with": what comes after is the message. */
        private val LEAD_IN = Regex("^(?:yes |yeah |sure |okay |ok )?(?:just |please |can you |could you )?(?:reply|respond|tell (?:her|him|them)|say|text back|write back|send)(?: back)?(?: that| with| to)?\\b")
        private val READ_IT = Regex("^(?:read|read it|read that|read it out|go ahead|what does it say|what did (?:he|she|they) say|let's hear it)\\b")
        private val CHANGE = Regex("^(?:change it to|make it|instead say|no say|actually say)")
        internal val CHANGE_TO = CHANGE
        private val SEND_IT = Regex("^(?:send|send it|send that|go ahead and send)")
        /** "Change it" alone: dictate the message again. */
        internal val CHANGE_BARE = Regex("^(?:change it|change that|redo it|start over|edit it|try again)$")
        /**
         * The whole utterance must be a plain yes before a text goes: "send it", "yes please",
         * "go ahead". Anything with more in it (a question, "yes but ...") is not a go-ahead.
         */
        internal val CONFIRM_YES = Regex("^(?:(?:yes|yeah|yep|yup|sure|okay|ok|affirmative|correct|please)(?: please)?(?: send(?: it| that)?)?|send(?: it| that)?(?: now)?|go ahead(?: and send(?: it)?)?|do it|that's right|sounds good|send it please)$")
        private val READ_FULL = Regex("^(?:read|read it|read it all|read all|all of it|all|the whole thing|whole thing|everything|the full (?:message|thing)|full|the whole message)\\b")
        private val GIST_WORD = Regex("\\b(?:gist|summary|summarize|short|shorter|brief|quick|first part)\\b")
        /** Up to this many words, a sentence at "Reply?" is taken as the reply. */
        const val REPLY_MAX_WORDS = 15
        /** Openings that mean a question or a command for the assistant, not a reply. */
        private val NOT_A_REPLY = Regex("^(?:hey isaac|isaac|what|how|why|when|where|who|which|can you|could you|would you|will you|is it|are|do you|does|did|set|start|stop|call|text|remind|play|pause|skip|take a|read|open|navigate|turn)\\b")
        private val YES_CONNECTOR = Regex("^(?:yes|yeah|yep|sure|okay|ok) (?:but|and)\\b")
        private val YES = Regex("^(?:yes|yeah|yep|yup|sure|okay|ok|go ahead|do it|please do|correct|that's right|sounds good)\\b")
        private val NO = Regex("^(?:no|nope|nah|not now|later|ignore|ignore it|skip|skip it|never mind|cancel|don't)\\b")
        private val YES_FILLER = setOf("yes", "yeah", "yep", "sure", "okay", "ok", "please", "go", "ahead", "do", "it", "reply", "i", "want", "to", "let's")
        private val CANCEL = Regex("\\b(?:cancel|never mind|forget it|don't send)\\b")
        private val NEGATION = Regex("\\b(?:no|not|don't|wait|stop|cancel)\\b")

        fun norm(s: String) = SpokenText.norm(s, digits = false)

        fun isYes(said: String) = YES.containsMatchIn(said) && !NEGATION.containsMatchIn(said)
        fun isNo(said: String) = NO.containsMatchIn(said)

        /** The words of [raw] after as many words as [said] has before index [normEnd] ([said] is norm(raw)), with leading , : . trimmed. */
        internal fun afterWords(raw: String, normEnd: Int, said: String): String {
            val consumed = said.substring(0, normEnd.coerceAtMost(said.length)).trim().split(' ').filter { it.isNotEmpty() }.size
            val words = raw.trim().split(Regex("\\s+"))
            return words.drop(consumed).joinToString(" ").trim().trimStart(',', ':', '.', ' ')
        }

        fun who(t: IncomingText): String {
            val via = if (t.app.isBlank() || t.app.equals("Messages", true)) "" else " on ${t.app}"
            return if (t.group != null) "Message from ${t.sender} in ${t.group}$via" else "Message from ${t.sender}$via"
        }

        fun shorten(body: String): String = capWords(body, MAX_SPOKEN_WORDS)

        internal fun wordCount(text: String) = text.trim().split(Regex("\\s+")).count { it.isNotEmpty() }

        internal fun capWords(body: String, max: Int): String {
            val words = body.trim().trimEnd('.', '!', '?').split(Regex("\\s+"))
            return if (words.size <= max) words.joinToString(" ")
            else words.take(max).joinToString(" ") + ", and more"
        }

        /** The first sentence of [body], cut at [GIST_WORDS] words. */
        fun gist(body: String): String {
            val first = body.trim().split(Regex("(?<=[.!?])\\s+")).firstOrNull().orEmpty()
            return capWords(first, GIST_WORDS)
        }

        private fun firstName(t: IncomingText?) = t?.sender?.substringBefore(' ')?.ifBlank { null } ?: "them"
    }
}
