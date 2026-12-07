package app.wakelark.calls

import app.wakelark.texts.TextReplyFlow

/**
 * Phone calls by voice, decided on the phone. Two directions:
 *
 *   "Call Natalie"            -> "Calling Natalie, mobile."  3 s with the mic open, then [commit]
 *                                dials. "cancel" / "no" / "wait" in those 3 s stops it.
 *   two contacts match        -> "Natalie Smith or Natalie Jones?" The answer is remembered
 *                                for that name, so the question comes once.
 *   a call rings              -> "Call from Natalie. Answer?" yes / answer -> [Step.Answer];
 *                                no / silence -> cancelled tone, the phone keeps ringing.
 *   "Text Natalie saying ..."  -> "To Natalie Smith: <words>. Send it?" and only a spoken yes gives
 *                                [Step.SendText] (the opt-in requireYes=false mode says "Sending." and
 *                                uses the 3 s window). Recipient and words are read back together,
 *                                so one listen checks both (user request, 2026-10-27).
 *                                With no words: "What should I say to Natalie?"
 *
 * Starred contacts (the phone's own favourites) win a tie, so the few numbers called most
 * need no list of their own. Pure Kotlin, so the matching and the never-dial-unheard rule
 * have unit tests; [Dialer] is the Android side.
 */
class CallFlow(
    private val contacts: () -> List<Candidate>,
    private val remembered: (String) -> Long? = { null },
    private val remember: (String, Long) -> Unit = { _, _ -> },
    /**
     * True (the default): a new text is read back and waits for a spoken yes ("Send it?").
     * False is the opt-in, less safe mode: it goes after the countdown. Calls always use the
     * countdown, since hanging up undoes a call and nothing undoes a text.
     */
    private val requireYes: () -> Boolean = { true },
) {
    /** One phone number of one contact. [type] is a [Kind]. */
    data class Candidate(
        val contactId: Long,
        val name: String,
        val number: String,
        val type: Kind,
        val starred: Boolean = false,
        val primary: Boolean = false,
    )

    enum class Kind(val spoken: String) { MOBILE("mobile"), HOME("home"), WORK("work"), OTHER("") }

    sealed class Step {
        data class Say(val text: String) : Step()
        data class Countdown(val text: String) : Step()
        data class Dial(val number: String, val name: String) : Step()
        data class SendText(val number: String, val name: String, val body: String) : Step()
        object Answer : Step()
        object Cancelled : Step()
        object NotMine : Step()
    }

    enum class State { IDLE, CHOOSING, COUNTDOWN, INCOMING, DICTATING, CONFIRMING }

    var state = State.IDLE
        private set
    private var asked = ""
    private var kind: Kind? = null
    private var options: List<List<Candidate>> = emptyList()
    private var chosen: Candidate? = null
    /** Non-null when this is a new text rather than a call; "" until dictated. */
    private var body: String? = null

    val awaitingAnswer get() = state == State.CHOOSING || state == State.INCOMING || state == State.DICTATING || state == State.CONFIRMING

    /** A question the flow itself asked and may ask again when nobody answers; a ringing call is not one. */
    val reasksOnSilence get() = state == State.CHOOSING || state == State.DICTATING || state == State.CONFIRMING

    /** Who is on offer at "which one?", first name of each, in the order asked. */
    fun choiceNames(): List<String> = if (state == State.CHOOSING) options.map { it.first().name } else emptyList()

    fun reset() {
        state = State.IDLE
        asked = ""
        kind = null
        options = emptyList()
        chosen = null
        body = null
    }

    /** A call is ringing: the question to ask. */
    fun incoming(caller: String): String {
        reset()
        state = State.INCOMING
        return "Call from ${caller.ifBlank { "an unknown number" }}. Answer?"
    }

    /** The ringing stopped (answered on the phone, or the caller hung up). True if it was on offer. */
    fun callGone(): Boolean {
        if (state != State.INCOMING) return false
        reset()
        return true
    }

    fun handle(utterance: String): Step {
        val said = TextReplyFlow.norm(utterance)
        return when (state) {
            State.IDLE -> idle(utterance)
            State.CHOOSING -> choosing(said)
            State.COUNTDOWN -> countingDown(said)
            State.INCOMING -> incomingAnswer(said)
            State.DICTATING -> dictating(said, utterance)
            State.CONFIRMING -> confirming(said, utterance)
        }
    }

    fun silence(): Step {
        if (!awaitingAnswer) return Step.NotMine
        reset()
        return Step.Cancelled
    }

    /** The countdown ended (the 3 s ran out, or a yes or "call now" was said): dial the call, or send the text when this was a text. */
    fun commit(): Step {
        val c = chosen
        if (state != State.COUNTDOWN || c == null) return Step.NotMine
        val text = body
        reset()
        return if (text != null) Step.SendText(c.number, c.name, text) else Step.Dial(c.number, c.name)
    }

    private fun idle(raw: String): Step {
        dialedNumber(raw)?.let { digits ->
            // A number the assistant looked up ("[[do: call +1 713 555 0100]]"): no contact to match, same 3 s window.
            asked = digits; kind = null; body = null
            chosen = Candidate(0L, digits, digits, Kind.OTHER)
            state = State.COUNTDOWN
            return Step.Countdown("Calling $digits.")
        }
        val text = TextCommand.parse(raw)
        val cmd = text?.let { CallCommand(it.name, CallFlow.Kind.MOBILE) } ?: CallCommand.parse(raw) ?: return Step.NotMine
        asked = cmd.name
        kind = cmd.kind
        body = text?.body
        val matches = match(cmd.name, contacts())
        if (matches.isEmpty()) {
            reset()
            return Step.Say("I couldn't find ${cmd.name} in your contacts.")
        }
        val byContact = matches.groupBy { it.contactId }.values.toList()
        remembered(norm(cmd.name))?.let { id -> byContact.firstOrNull { it.first().contactId == id }?.let { return pick(it) } }
        if (byContact.size == 1) return pick(byContact[0])
        val starred = byContact.filter { g -> g.any { it.starred } }
        if (starred.size == 1) return pick(starred[0])
        options = (starred + byContact.filter { it !in starred }).take(MAX_OPTIONS)
        state = State.CHOOSING
        return Step.Say(options.joinToString(", ", postfix = "?") { it.first().name }.replaceLastComma())
    }

    private fun choosing(said: String): Step {
        if (TextReplyFlow.isNo(said) || shortCancel(said)) {
            reset()
            return Step.Cancelled
        }
        val ordinal = ORDINALS.entries.firstOrNull { (re, _) -> re.containsMatchIn(said) }?.value
        val hit = if (ordinal != null) options.getOrNull(ordinal)?.let { listOf(it) }.orEmpty()
            else options.filter { g -> match(said, g).isNotEmpty() || said.split(' ').any { w -> w.length >= 3 && tokens(g.first().name).any { it.startsWith(w) } } }
        if (hit.size == 1) {
            remember(norm(asked), hit[0].first().contactId)
            return pick(hit[0])
        }
        reset()
        return Step.NotMine
    }

    private fun countingDown(said: String): Step {
        if ((TextReplyFlow.isYes(said) || CALL_NOW.containsMatchIn(said)) && !NEGATION.containsMatchIn(said)) return commit()
        // Anything else said in the 3 s stops it: dialling a number he was talking over is the bad outcome.
        reset()
        return Step.Cancelled
    }

    /** "Send it?" after the read-back of a new text: only a plain yes sends it. */
    private fun confirming(said: String, raw: String): Step {
        val c = chosen
        if (c != null) {
            if (TextReplyFlow.CHANGE_BARE.matches(said)) {
                body = ""
                state = State.DICTATING
                return Step.Say("What should I say to ${c.name.substringBefore(' ')}?")
            }
            TextReplyFlow.CHANGE_TO.find(said)?.let { m ->
                val words = TextReplyFlow.afterWords(raw, m.range.last + 1, said)
                if (words.isNotBlank()) { body = TextReplyFlow.formatDraft(words); return countdownFor(c) }
            }
            if (TextReplyFlow.CONFIRM_YES.matches(said)) {
                val text = body.orEmpty()
                reset()
                return Step.SendText(c.number, c.name, text)
            }
        }
        reset()
        return Step.Cancelled
    }

    private fun shortCancel(said: String) = said.split(' ').size <= 3 && CANCEL.containsMatchIn(said)

    private fun incomingAnswer(said: String): Step {
        if (TextReplyFlow.isNo(said) || DECLINE.containsMatchIn(said)) {
            reset()
            return Step.Cancelled
        }
        if (TextReplyFlow.isYes(said) || ANSWER.containsMatchIn(said)) {
            reset()
            return Step.Answer
        }
        reset()
        return Step.NotMine
    }

    private fun dictating(said: String, raw: String): Step {
        if (shortCancel(said) || TextReplyFlow.isNo(said) && said.split(' ').size <= 2) {
            reset()
            return Step.Cancelled
        }
        body = TextReplyFlow.formatDraft(raw)
        return countdownFor(chosen!!)
    }

    private fun pick(numbers: List<Candidate>): Step {
        val want = kind
        val c = numbers.firstOrNull { want != null && it.type == want }
            ?: numbers.firstOrNull { it.primary }
            ?: numbers.firstOrNull { it.type == Kind.MOBILE }
            ?: numbers.first()
        chosen = c
        val text = body
        if (text != null) {
            if (text.isBlank()) {
                state = State.DICTATING
                return Step.Say("What should I say to ${c.name.substringBefore(' ')}?")
            }
            body = TextReplyFlow.formatDraft(text)
            return countdownFor(c)
        }
        state = State.COUNTDOWN
        val label = if (numbers.size > 1 && c.type.spoken.isNotEmpty()) ", ${c.type.spoken}" else ""
        return Step.Countdown("Calling ${c.name}$label.")
    }

    private fun countdownFor(c: Candidate): Step {
        val readBack = "To ${c.name}: ${TextReplyFlow.spoken(body.orEmpty())}${TextReplyFlow.PAUSE}"
        if (requireYes()) {
            state = State.CONFIRMING
            return Step.Say("${readBack}Send it?")
        }
        state = State.COUNTDOWN
        return Step.Countdown("${readBack}Sending.")
    }

    companion object {
        private const val MAX_OPTIONS = 3
        private val NUMBER_CALL = Regex("^\\s*(?:please )?(?:call|dial|phone) (\\+?[\\d][\\d\\s().-]{5,}\\d)\\s*\\.?\\s*$", RegexOption.IGNORE_CASE)

        /** "call +1 713-555-0100" as plain digits (leading + kept), or null when it is not a number of 7 to 15 digits. */
        fun dialedNumber(utterance: String): String? {
            val raw = NUMBER_CALL.matchEntire(utterance)?.groupValues?.get(1) ?: return null
            val digits = raw.filter { it.isDigit() }
            return if (digits.length in 7..15) (if (raw.startsWith("+")) "+" else "") + digits else null
        }
        private val CANCEL = Regex("\\b(?:cancel|never mind|forget it|stop)\\b")
        private val NEGATION = Regex("\\b(?:no|not|don't|wait|stop|cancel)\\b")
        private val CALL_NOW = Regex("^(?:call|call (?:now|it|them|her|him)|go|dial)\\b")
        private val ANSWER = Regex("^(?:answer|answer it|pick up|pick it up|take it|accept)\\b")
        private val DECLINE = Regex("^(?:decline|ignore|let it ring|send (?:it )?to voicemail|not now)\\b")
        private val ORDINALS = linkedMapOf(
            Regex("\\b(?:first|first one|number one|the one)\\b") to 0,
            Regex("\\b(?:second|second one|number two)\\b") to 1,
            Regex("\\b(?:third|third one|number three)\\b") to 2,
        )

        private val NOT_LETTER = Regex("[^a-z ]")
        private val SPACES = Regex("\\s+")
        private val HARD_C = Regex("^c(?=[aou])")
        private val SOFT_C = Regex("^c(?=[ei])")
        private val DOUBLED = Regex("(.)\\1")
        private val INNER_H = Regex("(?<=.)h")
        private val END_Y = Regex("y$")

        fun norm(s: String) = s.lowercase().replace(NOT_LETTER, " ").replace(SPACES, " ").trim()
        private fun tokens(s: String) = norm(s).split(' ').filter { it.isNotEmpty() }.map(::sound)

        /**
         * Spelling to sound for matching: "Raphael" and "Rafael", "Katherine" and "Catherine",
         * "Jon" and "John" compare equal. Speech recognition writes the common spelling, the
         * contact list has his (2026-10-27: a "ph" spelling matched another contact, not the "f" spelling in the list).
         */
        internal fun sound(w: String): String = w
            .replace("ph", "f").replace("ck", "k").replace("kh", "k").replace("th", "t")
            .replace(HARD_C, "k").replace(SOFT_C, "s").replace("q", "k")
            .replace(DOUBLED, "$1").replace(INNER_H, "").replace(END_Y, "i")

        /**
         * Numbers whose contact name fits what was said. Every spoken word must match a
         * different word of the name, as a prefix ("mel" in "Natalie"), or within one letter at
         * five letters or two from six, since speech recognition spells names its own way
         * ("nataly"). Exact whole-name matches beat prefix matches.
         */
        fun match(spoken: String, all: List<Candidate>): List<Candidate> {
            val scored = scored(spoken, all)
            val best = scored.maxOfOrNull { it.second } ?: return emptyList()
            // "Maria" with contacts "Maria" and "Mariana": the exact one is meant.
            return scored.filter { it.second == best }.map { it.first }
        }

        /** Every number the words fit, the most exact names first: a lookup lists "Samantha" after "Sam", where a call would pick Sam. */
        fun ranked(spoken: String, all: List<Candidate>): List<Candidate> =
            scored(spoken, all).sortedByDescending { it.second }.map { it.first }

        /** Each candidate the words fit, with how many of the words matched a name exactly. */
        private fun scored(spoken: String, all: List<Candidate>): List<Pair<Candidate, Int>> {
            val want = tokens(spoken)
            if (want.isEmpty()) return emptyList()
            return all.mapNotNull { c ->
                val have = tokens(c.name).toMutableList()
                var exact = 0
                for (w in want) {
                    val i = have.indexOfFirst { it == w }.takeIf { it >= 0 }
                        ?: have.indexOfFirst { it.startsWith(w) && w.length >= 2 }.takeIf { it >= 0 }
                        ?: have.indexOfFirst { close(w, it) }.takeIf { it >= 0 }
                        ?: return@mapNotNull null
                    if (have[i] == w) exact++
                    have.removeAt(i)
                }
                c to exact
            }
        }

        /** Letters that may differ: none under five letters, one at five, two from six ("nataly" for "natalie"). */
        internal fun close(a: String, b: String): Boolean {
            val allowed = when { minOf(a.length, b.length) >= 6 -> 2; minOf(a.length, b.length) >= 5 -> 1; else -> 0 }
            return allowed > 0 && kotlin.math.abs(a.length - b.length) <= allowed && distance(a, b) <= allowed
        }

        private fun distance(a: String, b: String): Int {
            var prev = IntArray(b.length + 1) { it }
            for (i in 1..a.length) {
                val cur = IntArray(b.length + 1)
                cur[0] = i
                for (j in 1..b.length) cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
                prev = cur
            }
            return prev[b.length]
        }

        private fun String.replaceLastComma(): String {
            val k = lastIndexOf(", ")
            return if (k < 0) this else substring(0, k) + " or " + substring(k + 2)
        }
    }
}

/** "Call Natalie", "call Maria at work", "phone mom on her mobile". */
data class CallCommand(val name: String, val kind: CallFlow.Kind?) {
    companion object {
        private val RE = Regex("^(?:hey isaac )?(?:please |can you |could you )?(?:call|phone|dial|ring) (.+?)(?: (?:on|at) (?:(?:his|her|their|the) )?(mobile|cell|cell phone|work|office|home))?(?: phone)?(?: for me)?(?: please| now)?$")
        private val NOT_NAMES = setOf("it", "me", "that", "this", "back", "him", "her", "them", "you", "someone", "somebody", "a", "the", "it a day", "an", "uber", "a taxi")

        fun parse(utterance: String): CallCommand? {
            val m = RE.matchEntire(CallFlow.norm(utterance)) ?: return null
            val name = m.groupValues[1].removePrefix("back ").trim()
            if (name.isEmpty() || name in NOT_NAMES || name.substringBefore(' ') in NOT_NAMES || name.split(' ').size > 4 || name.startsWith("a ") || name.startsWith("the ")) return null
            val kind = when (m.groupValues[2]) {
                "mobile", "cell", "cell phone" -> CallFlow.Kind.MOBILE
                "work", "office" -> CallFlow.Kind.WORK
                "home" -> CallFlow.Kind.HOME
                else -> null
            }
            return CallCommand(name, kind)
        }
    }
}

/** "Text Natalie saying on my way", "send a text to Maria that says ...", "send a message to Dan". */
data class TextCommand(val name: String, val body: String) {
    companion object {
        private val WITH_BODY = Regex("^(?:hey isaac )?(?:please |can you |could you )?(?:send (?:a )?(?:text|message|text message) to|text|message) (.+?)(?:,)? (?:saying|that says|and say|and tell (?:her|him|them)|say|tell (?:her|him|them))(?: that)? (.+)$")
        private val NOT_TEXT_CHAR = Regex("[^a-z0-9' ,.?!]")
        private val SPACES = Regex("\\s+")
        private val NO_BODY = Regex("^(?:hey isaac )?(?:please |can you |could you )?(?:send (?:a )?(?:text|message|text message) to|text|message) ([a-z' ]+?)(?: please)?$")

        fun parse(utterance: String): TextCommand? {
            val said = utterance.lowercase().replace(NOT_TEXT_CHAR, " ").replace(SPACES, " ").trim().trimEnd('.', '!')
            WITH_BODY.matchEntire(said)?.let { m ->
                val name = CallFlow.norm(m.groupValues[1])
                if (name.isEmpty() || name.split(' ').size > 4) return null
                // Keep the words as said (case and punctuation come from formatDraft).
                val cut = utterance.lowercase().indexOf(m.groupValues[2].take(12))
                val body = if (cut >= 0) utterance.substring(cut) else m.groupValues[2]
                return TextCommand(name, body.trim())
            }
            NO_BODY.matchEntire(said)?.let { m ->
                val name = CallFlow.norm(m.groupValues[1])
                if (name.isEmpty() || name.split(' ').size > 3 || name in setOf("me", "back", "him", "her", "them")) return null
                return TextCommand(name, "")
            }
            return null
        }
    }
}
