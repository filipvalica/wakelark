package app.wakelark.commands

/** Spoken control of the chat's player. It is not behind the Media phone-command switch: that switch is about other apps.
 * "Play the podcast" needs an audio card in the chat; the rest only mean this player while a file is loaded, so "pause"
 * with nothing loaded still goes to the media command as before.
 */
sealed class ChatAudioCommand {
    object Play : ChatAudioCommand()
    object Pause : ChatAudioCommand()
    object Resume : ChatAudioCommand()
    object Stop : ChatAudioCommand()
    data class Seek(val ms: Int) : ChatAudioCommand()

    companion object {
        private const val THING = "(?:the |that |this |my )?(?:podcast|episode|audio|recording|mp3|audio file|file)"
        private val PLAY = Regex("^(?:play|start|listen to|put on|play me)(?: the)? (?:new |latest |last )?$THING(?: again| now| please)?$")
        private val PAUSE = Regex("^(?:pause|hold)(?: it| that| $THING)?(?: please)?$")
        private val RESUME = Regex("^(?:resume|continue|unpause|keep playing|carry on|play)(?: it| that| $THING| playing)?(?: please)?$")
        private val STOP = Regex("^(?:stop|close|end)(?: it| playing| $THING)(?: please)?$")
        private const val AMOUNT = "(?: (\\d+|[a-z]+(?: [a-z]+)?) (seconds?|secs?|minutes?|mins?))?"
        private val BACK = Regex("^(?:go |skip |jump )?back$AMOUNT$|^rewind$AMOUNT$")
        private val FORWARD = Regex("^(?:go |skip |jump )?(?:forward|ahead)$AMOUNT$|^fast forward$AMOUNT$")

        /** The amount said, through the reply seek's number words ("thirty", "a minute"); 30 s when none. */
        private fun secs(m: MatchResult): Int? {
            val g = m.groupValues.drop(1).filter { it.isNotEmpty() }
            if (g.isEmpty()) return 30
            return app.wakelark.service.ReplySeek.seconds(g[0], g.getOrElse(1) { "s" })?.coerceIn(1, 3600)
        }

        /** [hasCard]: the chat holds an audio card; [loaded]: the player has a file. */
        fun parse(utterance: String, hasCard: Boolean, loaded: Boolean): ChatAudioCommand? {
            val s = utterance.lowercase().replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()
                .replace(Regex("^(?:hey isaac |isaac )?(?:(?:ok|okay|please|can you|could you) )*"), "").trim()
            if (hasCard && PLAY.matches(s)) return Play
            if (!loaded) return null
            return when {
                PAUSE.matches(s) -> Pause
                RESUME.matches(s) -> Resume
                STOP.matches(s) -> Stop
                else -> BACK.matchEntire(s)?.let { m -> secs(m)?.let { Seek(-it * 1000) } } ?: FORWARD.matchEntire(s)?.let { m -> secs(m)?.let { Seek(it * 1000) } }
            }
        }
    }
}
