package app.wakelark.flashlight

import app.wakelark.util.SpokenText

/**
 * Spoken flashlight commands, matched on the phone: "flashlight on", "turn on the torch", "turn the
 * flashlight off", "light on", "turn off the light", "toggle the flashlight".
 *
 * "Light" alone counts only as a whole short sentence with no place or other word ("turn off the
 * light"), never "lights" (that is the smart home) and never "the light in the kitchen". Pure Kotlin
 * so the matching has table tests; [FlashlightControl] does the Android side.
 */
enum class FlashlightCommand { ON, OFF, TOGGLE;

    companion object {
        const val DIRECTIVE_EXAMPLE = "flashlight on"

        private const val DET = "(?:(?:the|my) )?"
        /** Flashlight words: always the torch. */
        private const val FL = "(?:phone(?:'s)? )?(?:flash ?light|torch)"
        /** "light" alone: only in these exact shapes. */
        private const val LT = "(?:phone(?:'s)? )?light"
        private const val ON_V = "(?:turn|switch|put|flip|power)"
        private val LEAD = Regex("^(?:(?:hey )?isaac )?(?:can you |could you |would you |will you |please )*")
        private val TRAILING = Regex("(?: (?:please|now|thanks|thank you|isaac))+$")

        private fun rules(word: String, light: Boolean) = listOf(
            ON to Regex("^(?:$ON_V on $DET$word|$ON_V $DET$word on|$DET$word on)$"),
            OFF to Regex("^(?:$ON_V off $DET$word|$ON_V $DET$word off|$DET$word off)$"),
        ) + if (light) emptyList() else listOf(
            ON to Regex("^(?:enable|activate|use|start) $DET$word$"),
            OFF to Regex("^(?:disable|deactivate|kill|stop) $DET$word$"),
            TOGGLE to Regex("^(?:toggle|flip) $DET$word$"),
        )
        private val RULES = rules(FL, false) + rules(LT, true)

        fun parse(utterance: String): FlashlightCommand? {
            val s = SpokenText.norm(utterance)
                .replace(LEAD, "").replace(TRAILING, "").trim()
            if (s.isEmpty() || s.split(' ').size > 6) return null
            return RULES.firstOrNull { (_, re) -> re.matches(s) }?.first
        }
    }
}

/** What the phone says for a flashlight attempt: one place, so every ending has a line and a test. */
object FlashlightReply {
    enum class Result { ON, OFF, BUSY, NO_FLASH, ERROR }

    fun line(result: Result): String = when (result) {
        Result.ON -> "Flashlight on."
        Result.OFF -> "Flashlight off."
        Result.BUSY -> "The camera is busy, close the camera first."
        Result.NO_FLASH -> "This phone has no flashlight."
        Result.ERROR -> "I couldn't change the flashlight."
    }

    /** The state a command asks for, given what is known now ([isOn] null: not known yet). */
    fun wanted(cmd: FlashlightCommand, isOn: Boolean?): Boolean = when (cmd) {
        FlashlightCommand.ON -> true
        FlashlightCommand.OFF -> false
        FlashlightCommand.TOGGLE -> isOn != true
    }

    /** True when a toggle cannot be answered yet: the torch state is unknown and the callback that reports it is not registered. */
    fun needsProbe(cmd: FlashlightCommand, isOn: Boolean?, watching: Boolean): Boolean =
        cmd == FlashlightCommand.TOGGLE && isOn == null && !watching

    /** A short tone says it when the cue style is Tones; BUSY and the errors are always spoken, since a tone cannot say why. */
    fun toneOk(result: Result) = result == Result.ON || result == Result.OFF
}
