package app.wakelark.texts

import app.wakelark.util.SpokenText

/**
 * Stopping an announcement or a read-out at once. On 2026-11-05 an incoming text was
 * announced, three spoken "no"s did not stop the read-out, and the message came back again. Two pieces,
 * both pure: the words that stop it ([isStop]), and when talking over the phone's own voice is allowed
 * ([talkOverAllowed]): over the body of a message being read, where nothing is waiting for a quick yes,
 * but not over "Read it?" or "Send it?", where a spoken "yes" would cut the question off and be lost.
 */
object AnnounceStop {
    private val STOP = Regex(
        "^(?:no|nope|nah|stop|stop it|stop reading|stop that|not now|never mind|skip|skip it|cancel|quiet|enough|that's enough|shut up|don't read it|ignore it|ignore)" +
            "(?:\\s+(?:please|thanks|thank you))?$",
    )

    /** True for a short utterance that is only a stop word ("no", "stop", "not now"). */
    fun isStop(said: String): Boolean = STOP.matches(SpokenText.norm(said, digits = false))

    /** Talk-over (any speech stops the line) is on while the body of a message is read out. */
    fun talkOverAllowed(state: TextReplyFlow.State): Boolean = state == TextReplyFlow.State.READ
}
