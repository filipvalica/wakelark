package app.wakelark.volume

import app.wakelark.util.SpokenText

import app.wakelark.timers.TimerCommand
import kotlin.math.roundToInt

/**
 * Spoken volume commands, matched on the phone: "volume up", "turn it down a lot", "louder",
 * "set volume to 5" (0 to 10), "volume 50 percent", "max volume", "mute", "unmute", "what's the
 * volume". Whole sentence only: "how loud is too loud", "turn up the heat" and "the volume of a
 * sphere" belong to the assistant.
 *
 * Pure Kotlin so the matching and the arithmetic ([VolumePlan]) have table tests.
 */
sealed class VolumeCommand {
    /** [steps] of about 10 percent each; "a lot" is [LOT] steps. */
    data class Up(val steps: Int) : VolumeCommand()
    data class Down(val steps: Int) : VolumeCommand()
    /** 0 to 100 percent of the stream. */
    data class Set(val percent: Int) : VolumeCommand()
    object Mute : VolumeCommand() { override fun toString() = "Mute" }
    object Unmute : VolumeCommand() { override fun toString() = "Unmute" }
    object Query : VolumeCommand() { override fun toString() = "Query" }

    companion object {
        const val LOT = 3
        const val DIRECTIVE_EXAMPLE = "volume to 5"

        private const val DET = "(?:(?:the|my) )?"
        private const val THING = "(?:volume|sound|music|audio)"
        private const val AMOUNT = "(?: (?:a lot|a bit|a little bit|a little|a notch|a touch|slightly|some|more|much|way up|way|lots|loads|a ton))?"
        private const val AMOUNT_BEFORE = "(?:(?:a lot|a bit|a little bit|a little|a notch|a touch|slightly|some|much|way|lots|loads|a ton) )?"
        private const val IT = "(?:it|that|this)"
        private const val UP = "up"
        private const val DOWN = "down"
        private const val LOUDER = "(?:louder|higher)"
        private const val QUIETER = "(?:quieter|softer|lower)"
        // "make it lower" / "get it higher" are ordinary answers to the assistant (a shelf, a thermostat): with
        // a bare "it" only the sound words count; higher and lower need a volume word beside them.
        private const val LOUDER_IT = "louder"
        private const val QUIETER_IT = "(?:quieter|softer)"
        private val LEAD = Regex("^(?:(?:hey )?isaac )?(?:can you |could you |would you |will you |please )*")
        private val TRAILING = Regex("(?: (?:please|now|thanks|thank you|isaac))+$")

        /** The ways to say it: [dir] the particle, [cmp] the comparative, [verbs] the verbs that carry the direction themselves. */
        private fun adjust(dir: String, cmp: String, cmpIt: String, verbs: String, bare: String) = listOf(
            // turn it up / turn the volume up a bit / crank the music up
            Regex("^(?:turn|crank|pump) (?:$IT|$DET$THING) $dir$AMOUNT$"),
            // turn up the volume
            Regex("^(?:turn|crank|pump) $dir $DET$THING$AMOUNT$"),
            // raise the volume / lower the music a bit
            Regex("^(?:$verbs) $DET$THING(?: $dir)?$AMOUNT$"),
            // volume up / music down
            Regex("^$DET$THING $dir$AMOUNT$"),
            // make it louder / get it quieter (sound words only)
            Regex("^(?:make|get) $IT $AMOUNT_BEFORE$cmpIt$"),
            // make the music a bit quieter / make the volume lower
            Regex("^(?:make|get) $DET$THING $AMOUNT_BEFORE$cmp$"),
            // volume lower
            Regex("^$DET$THING $cmp$"),
            // louder / a bit quieter / much louder
            Regex("^$AMOUNT_BEFORE$bare$"),
        )
        private val UP_RULES = adjust(UP, LOUDER, LOUDER_IT, "raise|increase|boost|bump", "louder")
        private val DOWN_RULES = adjust(DOWN, QUIETER, QUIETER_IT, "lower|decrease|reduce|drop", "(?:quieter|softer)")
        private val LOT_WORDS = Regex("\\b(?:a lot|way|much|lots|loads|a ton)\\b")

        private val MAX = Regex("^(?:(?:set |turn |put )?$DET(?:volume|it|sound|music) (?:to |at )?(?:max|maximum|full|all the way up|100|100 percent)|(?:max|maximum|full) volume|turn it all the way up|volume all the way up|all the way up)$")
        private val SET = Regex("^(?:(?:set|change|put|turn|make) )?$DET(?:volume|sound level|sound|audio)(?: (?:to|at|on))? (\\d{1,3})( percent| out of 10)?$")
        private val MUTE = Regex("^mute(?: $IT| $DET(?:volume|sound|music|audio))?$")
        private val UNMUTE = Regex("^(?:unmute|un mute)(?: $IT| $DET(?:volume|sound|music|audio))?$")
        private val QUERY = Regex(
            "^(?:what(?:'s| is) $DET(?:current )?(?:volume|volume level|sound level)(?: (?:at|set to|now|right now))?|what(?:'s| is) $DET(?:volume|sound) (?:at|set to)(?: right now)?|check $DET(?:volume|sound level))$",
        )

        private fun norm(utterance: String): String {
            val s = SpokenText.norm(utterance.replace("%", " percent"))
            return TimerCommand.digits(s).replace(LEAD, "").replace(TRAILING, "").trim()
        }

        /** The volume command [utterance] is, or null when it is anything else. */
        fun parse(utterance: String): VolumeCommand? {
            val s = norm(utterance)
            if (s.isEmpty() || s.split(' ').size > 9) return null
            if (QUERY.matches(s)) return Query
            if (UNMUTE.matches(s)) return Unmute
            if (MUTE.matches(s)) return Mute
            if (MAX.matches(s)) return Set(100)
            SET.matchEntire(s)?.let { m ->
                val n = m.groupValues[1].toInt()
                // "volume 5" is on the 0 to 10 scale; only "percent" makes it a percentage.
                return if (m.groupValues[2].trim() == "percent") n.takeIf { it <= 100 }?.let { Set(it) }
                else n.takeIf { it <= 10 }?.let { Set(it * 10) }
            }
            val steps = if (LOT_WORDS.containsMatchIn(s)) LOT else 1
            if (UP_RULES.any { it.matches(s) } && !DOWN_RULES.any { it.matches(s) }) return Up(steps)
            if (DOWN_RULES.any { it.matches(s) }) return Down(steps)
            return null
        }
    }
}

/** The arithmetic: a spoken 0 to 10 scale over whatever range Android gives the stream. */
object VolumePlan {
    /** One step is about 10 percent of the range, never less than one notch. */
    fun stepSize(max: Int): Int = (max / 10.0).roundToInt().coerceAtLeast(1)

    /** 0 to 10, rounded: what is said. */
    fun scale10(level: Int, max: Int): Int = if (max <= 0) 0 else (level * 10.0 / max).roundToInt().coerceIn(0, 10)

    /** The level [cmd] asks for from [level] on a stream with [max], clamped to the range. Null for a command that is not a level change. */
    fun target(cmd: VolumeCommand, level: Int, max: Int, floor: Int = 0): Int? = when (cmd) {
        is VolumeCommand.Up -> (level + cmd.steps * stepSize(max)).coerceIn(floor, max)
        is VolumeCommand.Down -> (level - cmd.steps * stepSize(max)).coerceIn(floor, max)
        is VolumeCommand.Set -> (cmd.percent * max / 100).coerceIn(floor, max)  // rounds down: never above what was asked
        else -> null
    }

    /**
     * Said BEFORE the mute is applied: the app's own speech plays on the media stream (and on
     * the call stream only while it holds the earbuds), so a muted stream would make the report
     * itself silent. The hint is the way back.
     */
    const val MUTED_LINE = "Muted. Say unmute to bring sound back."
    const val MEDIA_MUTED_LINE = "Media is muted."
    const val MUTE_CALL_LINE = "I can't mute a call. Use the call screen."

    /** True when applying [cmd] (ending at [target]) leaves the stream silent, so the report is spoken before the change. */
    fun silences(cmd: VolumeCommand, target: Int?): Boolean = cmd == VolumeCommand.Mute || target == 0

    const val MAX_LINE = "Volume is at maximum."
    /** Up at the top of the phone's own scale on a Bluetooth link: only the car's knob can go louder. */
    const val MAX_CAR_LINE = "The phone is at full volume. Use the car's volume knob."

    /**
     * On a Bluetooth link the voice plays on the call stream, and a car may ignore the phone's level for it (v65: 2026-11-17
     * 18:00, three key presses were reported right and the Uconnect's loudness never changed). The report says so.
     */
    const val LINK_HINT = " If it sounds the same, use the car's volume knob."

    /**
     * What is said after a change. [muted]: a stream is muted whatever its level says. [bluetooth]: the voice plays over a car
     * or Bluetooth link, so the phone's maximum is not the end of the road. With the link held, mute touches only the media
     * stream, so a muted query says "Media is muted." rather than a plain "Muted.".
     */
    fun line(cmd: VolumeCommand, before: Int, after: Int, max: Int, muted: Boolean = false, bluetooth: Boolean = false): String = when {
        cmd == VolumeCommand.Mute -> MUTED_LINE
        cmd == VolumeCommand.Unmute -> "Unmuted. Volume ${scale10(after, max)}."
        cmd == VolumeCommand.Query -> if (muted) (if (bluetooth) MEDIA_MUTED_LINE else "Muted.") else "Volume ${scale10(after, max)}${if (bluetooth) " on the phone." + LINK_HINT else "."}"
        cmd is VolumeCommand.Up && after == before -> if (bluetooth) MAX_CAR_LINE else MAX_LINE
        cmd is VolumeCommand.Down && after == before -> "Volume is already at zero."
        else -> "Volume ${scale10(after, max)}.${if (bluetooth) LINK_HINT else ""}"
    }
}

/** Which Android streams a volume command moves. */
object VolumeStreams {
    /** AudioManager.STREAM_MUSIC and STREAM_VOICE_CALL, as plain ints so this stays testable. */
    const val MEDIA = 3
    const val CALL = 0

    /**
     * On a real call, the call stream. While the app holds the earbuds for the conversation its
     * own speech plays on the call stream and the music (paused for the moment) on the media
     * stream, so both move and "turn it up" works whichever was meant. Otherwise media. The
     * first stream is the one whose level is reported and checked for the maximum: the one the voice
     * plays on (ConversationAudio.playbackStream), the call stream while the earbuds or car are held.
     */
    fun of(inRealCall: Boolean, appHoldsHeadset: Boolean): List<Int> = when {
        inRealCall -> listOf(CALL)
        appHoldsHeadset -> listOf(CALL, MEDIA)
        else -> listOf(MEDIA)
    }

    /** Streams a mute may touch: never the call stream (the app's own speech, or the call itself). */
    fun mutable(streams: List<Int>): List<Int> = streams.filter { it != CALL }

    /** True when any stream a mute may touch is muted: "what's the volume" must not read the unmuted call stream while the media stream is muted. */
    fun anyMuted(streams: List<Int>, isMuted: (Int) -> Boolean): Boolean = mutable(streams).any(isMuted)

    /** The lowest level a stream may be set to: the call stream never goes to 0 (the app's speech plays on it). */
    fun floor(stream: Int): Int = if (stream == CALL) 1 else 0

    /** The level on a stream with range 0..[max] that reads as [scale10] (0 to 10). */
    fun levelFor(scale10: Int, max: Int): Int = (scale10 * max / 10).coerceIn(0, max)  // rounds down, like VolumePlan.target
}
