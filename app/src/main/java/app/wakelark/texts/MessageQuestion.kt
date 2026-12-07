package app.wakelark.texts

/**
 * Is this utterance a question about incoming messages? Decides, in Settings "When I ask"
 * mode, whether the phone attaches its recent messages to the turn (texts/LocalInbox).
 * Pure Kotlin and table-tested because it is the privacy line of that mode: a
 * false yes sends up to ten messages to the server with an unrelated question, a false no
 * only means the assistant says it saw none. So it leans to no.
 *
 * Not about messages, even with the word in it: sending or replying ("text Sam saying...",
 * "send a message to Alex", "reply to Sam", the phone's own text flow), and text that is not
 * a message ("read the text on this label", "the message of the film").
 */
object MessageQuestion {
    /** Not "chat": "start a new chat" is about the conversation with the assistant. */
    private const val NOUN = "(?:text messages?|texts?|messages?|dms?|whatsapps?|sms)"
    /** A noun followed by these is something else: "the text on the label", "the message of it". */
    private const val NOT_A_MESSAGE = "(?! (?:on|of|in|off|box|field|size)\\b)"
    private const val N = "$NOUN$NOT_A_MESSAGE\\b"

    /** Leading send or reply verbs: the user is writing a message, not asking about one. */
    private val SENDING = Regex("^(?:(?:can|could|would|will) you |please |i want to |i need to |i'd like to |let's )?(?:just )?" +
        "(?:send|text(?! messages?\\b)|message|reply|respond|write|tell(?! me\\b)|compose|draft|forward|email|answer|dm|whatsapp)\\b")

    private val ASKS = listOf(
        // "did anyone text me", "did my wife reply", "has Sam messaged", "did Alex get back to me".
        // Not "write": "did they write the report" is not about messages.
        Regex("\\b(?:did|has|have) (?!you\\b|i\\b|we\\b)(?:[a-z']+ ){1,2}?(?:text|texted|message|messaged|reply|replied|respond|responded|dm|dmed|get back|got back|gotten back)\\b"),
        // "tell me if anyone texted", "anyone text me?", "somebody messaged?"
        Regex("\\b(?:anyone|anybody|someone|somebody) (?:has )?(?:texted|messaged|dmed|replied|text me|message me)\\b"),
        // "who messaged", "who texted me", "who was that message from", "who sent that text"
        Regex("\\bwho (?:texted|messaged|wrote|dmed|replied|is texting|is messaging|was texting|sent (?:me )?(?:a |that |the |this )?$N|was (?:that|the|this) $N)"),
        // "any new messages", "new texts", "unread messages", "missed messages"
        Regex("\\b(?:any|anything|new|unread|missed|recent|latest) (?:new |unread |recent )?$N"),
        // "do I have any texts", "did I get a message", "did I miss a message", "have I got messages"
        Regex("\\b(?:do|did|have) i (?:have|get|got|receive|received|miss|missed) (?:any |a |an |new |any new |some |more )*$N"),
        // "read my last text", "read me the message", "replay the last message". Not "this":
        // "read this text" is about a photo or a screen.
        Regex("\\b(?:read|replay|repeat|reread|summari[sz]e|check|show)(?: me)? (?:my|the|that|his|her|their)(?: last| latest| new| recent| unread)? $N"),
        // "what was that message", "what did the text say", "what did Sam's message say". Past
        // tense only: "what does the text say" is usually a label in a photo.
        Regex("\\bwhat(?: was| were| did)(?: in)? (?:that|the|my|his|her|their|those|[a-z]+'s)(?: last| latest| new| recent)? $N"),
        // "what's in my messages", "what's my last text"
        Regex("\\bwhat(?:'s| is| are)(?: in my $N| (?:my|the) (?:last|latest|newest) $N)"),
        // "messages from Sam", "texts from my wife". Not "text from": "copy the text from the page".
        Regex("\\b(?:text messages|texts|messages?|dms?) from\\b"),
    )

    /** "What did Sam say": a message question only when Sam is someone who wrote recently. */
    private val WHAT_DID = Regex("\\bwhat did ([a-z']+(?: [a-z']+)?) (?:say|write|send|want|ask|reply)\\b")

    /**
     * True when [utterance] asks about incoming messages. [senders] are the names on the
     * messages the phone holds, so "what did Sam say" counts and "what did the forecast say"
     * does not. Give it the text after AssistantName.forParsing, so a leading custom name
     * reads as "isaac".
     */
    fun isAboutMessages(utterance: String, senders: Collection<String> = emptyList()): Boolean {
        val s = norm(utterance).replace(Regex("^(?:(?:hey|hi|ok|okay) )?isaac "), "")
        if (s.isEmpty() || SENDING.containsMatchIn(s)) return false
        if (ASKS.any { it.containsMatchIn(s) }) return true
        val who = WHAT_DID.find(s)?.groupValues?.get(1) ?: return false
        return senders.any { matchesName(who, it) }
    }

    /** The sender named in [utterance], for narrowing the attachment to them; null when none is. */
    fun senderIn(utterance: String, senders: Collection<String>): String? {
        val words = " ${norm(utterance)} "
        return senders.firstOrNull { name ->
            val full = norm(name)
            val first = full.substringBefore(' ')
            full.isNotEmpty() && (words.contains(" $full ") || (first.length >= 2 && words.contains(" $first ")) ||
                words.contains(" $first's "))
        }
    }

    private fun matchesName(said: String, sender: String): Boolean {
        val full = norm(sender)
        if (full.isEmpty()) return false
        return said == full || said == full.substringBefore(' ')
    }

    private fun norm(s: String) = s.lowercase().replace(Regex("[^\\p{L}' ]"), " ").replace(Regex("\\s+"), " ").trim()
}
