package app.wakelark.service

import app.wakelark.util.SpokenText

/**
 * Moving around inside a long spoken reply: "go back", "go back 30 seconds", "repeat that",
 * "skip ahead", "next", "go back to the start". Asked for on 2026-10-28 16:52 while driving:
 * a spoken digest can run for half an hour, and pause alone (v37, [ReplyHold]) is not enough
 * when a sentence was missed or a section is not wanted.
 *
 * The same words control the music player ([app.wakelark.media.MediaCommand]: "go back
 * 30 seconds", "skip"). The reply wins while one is playing, held or paused (within
 * "Keep a paused reply for" (Settings)) or just finished with the follow-up window still open; otherwise the
 * player gets them. [claims] is that rule.
 *
 * There is no audio position for a TTS reply, so time is estimated from characters at the
 * speech rate (about 15 a second at rate 1.0) and every jump lands on the start of a sentence.
 */
sealed class ReplySeek {
    data class Back(val seconds: Int) : ReplySeek()
    data class Forward(val seconds: Int) : ReplySeek()
    object Start : ReplySeek() { override fun toString() = "Start" }

    companion object {
        /** Plain "go back" / "skip": the same 30 s as the player's rewind and skip. */
        const val DEFAULT_SECONDS = 30
        /** "Repeat that" means the last sentence or two, not half a minute. */
        const val REPEAT_SECONDS = 10
        const val CHARS_PER_SECOND_AT_1X = 15.0

        private const val PLEASE = "(?: please| now)?"
        private val LEAD = Regex("^(?:(?:hey )?isaac )?(?:(?:ok|okay|sorry|wait|no) )*(?:can you |could you |please )?")

        private const val NUM = "(\\d+|[a-z]+(?: [a-z]+)?)"
        private const val UNIT = "(seconds?|secs?|minutes?|mins?)"

        private val START = Regex("^(?:go back to the (?:start|beginning|top)|back to the (?:start|beginning|top)|start (?:over|again|from the (?:start|beginning|top))|(?:read it |say it |play it )?from the (?:start|beginning|top)|restart(?: it| that)?|rewind to the (?:start|beginning))$PLEASE$")
        private val REPEAT = Regex("^(?:repeat|repeat that|repeat it|repeat the last (?:bit|part|sentence)|say that again|say it again|what was that again|come again)$PLEASE$")
        private val BACK_AMOUNT = Regex("^(?:go back|back up|back|rewind|jump back|skip back)(?: by)? $NUM $UNIT$PLEASE$")
        private val BACK = Regex("^(?:go back|back up|rewind|rewind (?:it|that|a bit)|go back a bit|go back a little|jump back|skip back)$PLEASE$")
        private val FORWARD_AMOUNT = Regex("^(?:skip ahead|skip forward|skip|jump ahead|jump forward|go forward|fast forward|forward)(?: by)? $NUM $UNIT$PLEASE$")
        private val FORWARD = Regex("^(?:skip|skip ahead|skip forward|skip that|skip this|skip it|next|jump ahead|go forward|fast forward|move on)$PLEASE$")

        private val WORD_NUMBERS = mapOf(
            "a" to 1, "an" to 1, "one" to 1, "a couple" to 2, "two" to 2, "three" to 3, "four" to 4,
            "five" to 5, "six" to 6, "ten" to 10, "fifteen" to 15, "twenty" to 20, "thirty" to 30,
            "forty" to 40, "forty five" to 45, "fifty" to 50, "sixty" to 60, "ninety" to 90,
            "a few" to 10, "few" to 10,
        )

        fun norm(s: String) = SpokenText.norm(s)

        /** The seek [text] asks for, or null when it is anything else. Ignores whether a reply is active. */
        fun parse(text: String): ReplySeek? {
            val said = norm(text).replace(LEAD, "").trim()
            if (said.isEmpty() || said.split(' ').size > 8) return null
            if (START.matches(said)) return Start
            if (REPEAT.matches(said)) return Back(REPEAT_SECONDS)
            BACK_AMOUNT.matchEntire(said)?.let { m -> return seconds(m.groupValues[1], m.groupValues[2])?.let { Back(it) } }
            if (BACK.matches(said)) return Back(DEFAULT_SECONDS)
            FORWARD_AMOUNT.matchEntire(said)?.let { m -> return seconds(m.groupValues[1], m.groupValues[2])?.let { Forward(it) } }
            if (FORWARD.matches(said)) return Forward(DEFAULT_SECONDS)
            return null
        }

        /**
         * The collision rule with the player's commands: the reply takes these words only while
         * [replyActive] (playing, held, paused within "Keep a paused reply for" (Settings), or in the follow-up
         * window right after it). Null means the words are left to the media commands.
         */
        fun claims(text: String, replyActive: Boolean): ReplySeek? = if (replyActive) parse(text) else null

        /**
         * The rule VoiceService applies. A reply that is playing, held or paused takes every
         * seek word. One that has already finished (reply window still open) takes only "go
         * back" and "start over": "skip" or "next" after the end has nothing to skip to, and is
         * more likely meant for the music player.
         */
        fun claimsFor(text: String, held: Boolean, finishedInFollowUp: Boolean): ReplySeek? {
            if (!held && !finishedInFollowUp) return null
            val seek = parse(text) ?: return null
            return if (held || seek !is Forward) seek else null
        }

        /**
         * Words that came from a promoted partial (the recognizer ended blank and its last half-heard guess was
         * used instead) never move the reply: 2026-11-13 18:29:33 a guessed "rewind" replayed the reply from
         * sentence 0. The held reply stays held, as after "stop", and "resume" picks it up.
         */
        fun mayRun(fromPromotedPartial: Boolean): Boolean = !fromPromotedPartial

        /** "thirty seconds", "a minute": also the chat player's back and forward (ui/ChatAudio.kt). */
        fun seconds(number: String, unit: String): Int? {
            val n = number.toIntOrNull() ?: WORD_NUMBERS[number] ?: return null
            if (n <= 0) return null
            return if (unit.startsWith("m")) n * 60 else n
        }

        /** Estimated speaking time of [sentence] at [rate] (Settings speech rate, 1.0 = normal). */
        fun durationMs(sentence: String, rate: Float): Long {
            val cps = CHARS_PER_SECOND_AT_1X * rate.coerceIn(0.25f, 4f)
            return (sentence.length / cps * 1000.0).toLong()
        }

        /**
         * Index of the sentence to restart from. [sentences] is the whole reply, spoken and not;
         * [playing] is the sentence that was playing (or sentences.size once it has all been
         * said) and [intoMs] how long it had been playing. The result is sentences.size when a
         * skip runs past the end of what is known.
         *
         * Back lands on the sentence that was playing N seconds earlier, so the missed words are
         * heard again in full. Forward lands on the sentence playing N seconds later, and always
         * moves on by at least one, so "skip" never repeats the sentence it was said over.
         */
        fun target(sentences: List<String>, playing: Int, intoMs: Long, seek: ReplySeek, rate: Float): Int {
            val size = sentences.size
            if (seek is Start || size == 0) return 0
            val starts = LongArray(size + 1)
            for (i in 0 until size) starts[i + 1] = starts[i] + durationMs(sentences[i], rate)
            val p = playing.coerceIn(0, size)
            val into = if (p < size) intoMs.coerceIn(0L, starts[p + 1] - starts[p]) else 0L
            val now = starts[p] + into
            fun sentenceAt(t: Long): Int {
                var i = 0
                while (i + 1 < size && starts[i + 1] <= t) i++
                return i
            }
            return when (seek) {
                is Back -> sentenceAt(now - seek.seconds * 1000L).coerceAtMost(p)
                is Forward -> {
                    val t = now + seek.seconds * 1000L
                    if (t >= starts[size]) size else maxOf(sentenceAt(t), p + 1).coerceAtMost(size)
                }
                Start -> 0
            }
        }
    }
}
