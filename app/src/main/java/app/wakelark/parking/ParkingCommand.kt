package app.wakelark.parking

import app.wakelark.timers.TimerCommand
import java.time.LocalTime

/**
 * "Remember where I parked" and the rest of the parking words (requested 2026-10-27 17:00):
 *  - [Save]: "remember where I parked", "I parked here", optionally "... and take a photo".
 *  - [Find]: "where did I park?", "where's my car?": distance, rough direction and how long ago.
 *  - [Walk]: "walk me to my car", "directions to my car": walking directions in Maps.
 *  - [Expires]: "parking expires in 3 hours", "parking is good until 5": a timer labelled parking.
 *  - [Forget]: "forget where I parked".
 *
 * Every pattern is the whole sentence, so "I parked here yesterday and got a ticket, what do I
 * do" stays with the assistant. Pure Kotlin so the matching has unit tests; [ParkingManager]
 * does the location side.
 */
sealed class ParkingCommand {
    data class Save(val withPhoto: Boolean) : ParkingCommand()
    object Find : ParkingCommand() { override fun toString() = "Find" }
    object Walk : ParkingCommand() { override fun toString() = "Walk" }
    object Forget : ParkingCommand() { override fun toString() = "Forget" }
    data class Expires(val durationMs: Long) : ParkingCommand()

    companion object {
        /** The label the parking timer carries, so "cancel the parking timer" finds it. */
        const val TIMER_LABEL = "parking"

        private const val CAR = "(?:my |the )?(?:car|truck|van|bike|motorbike|motorcycle|vehicle)"
        private const val TAIL = "(?: please| now| thanks| thank you| isaac)*"
        private const val PHOTO = "(?: and (?:take|snap|grab) (?:a |another )?(?:photo|picture|pic|snapshot)(?: of it| of the spot)?)"

        private val SAVE = Regex(
            "^(?:(?:remember|save|mark|note|keep track of) (?:where i(?:'ve| have)? parked|where (?:i left )?$CAR is|where i left $CAR|" +
                "(?:my |the )?(?:parking (?:spot|space|place)|car park spot)|$CAR(?:'s)? (?:location|spot))(?: here)?|" +
                "i(?:'ve| have| just)? parked(?: here| the car here| right here)?|i(?:'m| am) parked here|" +
                "(?:remember|save|mark) (?:this|my) (?:parking )?spot)($PHOTO)?$TAIL$",
        )
        private val FIND = Regex(
            "^(?:where(?:'d| did| have) i park(?:ed)?(?: $CAR)?|where(?:'s| is) $CAR(?: parked)?|where am i parked|" +
                "where did i leave $CAR|find $CAR|how far (?:away )?is $CAR|which way is $CAR|how far am i from $CAR)$TAIL$",
        )
        private val WALK = Regex(
            "^(?:(?:walk|take|lead|guide|get|navigate|bring) (?:me )?(?:back )?to $CAR|(?:walking )?directions (?:back )?to $CAR|" +
                "(?:navigate|navigation) (?:back )?to $CAR|show me the way (?:back )?to $CAR)$TAIL$",
        )
        private val FORGET = Regex(
            "^(?:forget|clear|delete|reset|erase) (?:where i parked|(?:my |the )?parking(?: spot| space| place)?|$CAR(?:'s)? (?:location|spot))$TAIL$",
        )
        private val EXPIRES_IN = Regex(
            "^(?:my |the )?(?:parking|meter|parking meter|parking ticket)(?: time)? (?:expires|runs out|ends|is up|finishes|will expire|will run out) in (.+?)$TAIL$|" +
                "^(?:my |the )?(?:parking|meter|parking meter|parking ticket) (?:is good|is paid|is valid|lasts|is paid up) for(?: another)? (.+?)$TAIL$|" +
                "^i (?:have|got|paid for) (.+?) (?:of|on the) (?:parking|meter)$TAIL$",
        )
        private val EXPIRES_AT = Regex(
            "^(?:my |the )?(?:parking|meter|parking meter|parking ticket)(?: time)? (?:expires|runs out|ends|is up|finishes) at (.+?)$TAIL$|" +
                "^(?:my |the )?(?:parking|meter|parking meter|parking ticket) (?:is good|is paid|is valid|lasts|is paid up|runs) (?:until|till|til) (.+?)$TAIL$",
        )
        private val CLOCK = Regex("^(\\d{1,2})(?:(?::| )(\\d{2}))?(?: ?(am|pm|a m|p m|o'clock|oclock))?$")

        private val LEAD = Regex("^(?:(?:hey )?isaac )?(?:(?:ok|okay|so) )?(?:can you |could you |would you |please |hey )*")

        fun norm(s: String) = s.lowercase().replace(Regex("[^a-z0-9': ]"), " ").replace(Regex("\\s+"), " ").trim()

        /** The command [utterance] is, or null when it is anything else. [now] reads "until 5". */
        fun parse(utterance: String, now: LocalTime = LocalTime.now()): ParkingCommand? {
            val said = norm(utterance).replace(LEAD, "").trim()
            if (said.isEmpty() || said.split(' ').size > 14) return null
            SAVE.matchEntire(said)?.let { m -> return Save(withPhoto = m.groupValues[1].isNotEmpty()) }
            if (FIND.matches(said)) return Find
            if (WALK.matches(said)) return Walk
            if (FORGET.matches(said)) return Forget
            EXPIRES_IN.matchEntire(said)?.let { m ->
                val amount = m.groupValues.drop(1).first { it.isNotEmpty() }
                val ms = TimerCommand.durationMs(TimerCommand.digits(amount)) ?: return null
                return if (ms in 60_000L..TimerCommand.MAX_MS) Expires(ms) else null
            }
            EXPIRES_AT.matchEntire(said)?.let { m ->
                val at = m.groupValues.drop(1).first { it.isNotEmpty() }
                return untilMs(at, now)?.let { Expires(it) }
            }
            return null
        }

        /**
         * "5", "5 pm", "5:30", "noon": how long from [now] until that time next comes round.
         * Without am or pm the nearer of the two is meant: "until 5" said at 2 pm is 5 pm, said
         * at 6 pm it is 5 am. Null when it is not a clock time.
         */
        internal fun untilMs(spoken: String, now: LocalTime): Long? {
            val s = TimerCommand.digits(spoken.trim()).replace(Regex("^(\\d{1,2}) (\\d{2})\\b"), "$1:$2")
            val target: List<LocalTime> = when (s) {
                "noon", "midday" -> listOf(LocalTime.NOON)
                "midnight" -> listOf(LocalTime.MIDNIGHT)
                else -> {
                    val m = CLOCK.matchEntire(s) ?: return null
                    val h = m.groupValues[1].toInt()
                    val min = m.groupValues[2].ifEmpty { "0" }.toInt()
                    if (h > 23 || min > 59) return null
                    when (m.groupValues[3].replace(" ", "")) {
                        "am" -> if (h in 1..12) listOf(LocalTime.of(h % 12, min)) else return null
                        "pm" -> if (h in 1..12) listOf(LocalTime.of(h % 12 + 12, min)) else return null
                        else -> if (h in 1..12) listOf(LocalTime.of(h % 12, min), LocalTime.of(h % 12 + 12, min)) else listOf(LocalTime.of(h, min))
                    }
                }
            }
            val nowS = now.toSecondOfDay().toLong()
            return target.map { t -> ((t.toSecondOfDay() - nowS + 86_400L) % 86_400L) * 1000L }
                .filter { it >= 60_000L }
                .minOrNull()
        }

        /** The answer to "Want walking directions?". */
        private val YES = Regex("^(?:yes|yeah|yep|yup|sure|ok|okay|please|yes please|go ahead|do it|sure thing|let's go|lets go|alright|walk me there|take me there)$TAIL$")
        private val NO = Regex("^(?:no|nope|no thanks|no thank you|not now|i'm fine|i'm good|that's fine|i know where it is)$TAIL$")

        fun isYes(utterance: String) = YES.matches(norm(utterance))
        fun isNo(utterance: String) = NO.matches(norm(utterance))
    }
}
