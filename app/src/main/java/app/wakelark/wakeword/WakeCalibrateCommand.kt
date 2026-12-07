package app.wakelark.wakeword

import app.wakelark.util.SpokenText

/**
 * "Calibrate the wake word": starts the guided calibration for the current listening setup by
 * voice. Needs the word "wake" so "calibrate the oven" or "calibrate my watch" go to the assistant.
 * Not on the phone-commands list (it is a setup step, not a daily command); the Settings button
 * "Calibrate wake for this setup" does the same.
 */
object WakeCalibrateCommand {
    private val FILLER = "(?:the |my |our |this |a )?"
    private val NOUN = "wake ?(?:up )?(?:word|words|phrase|listening|listener)?"
    private val TAIL = "(?: for this (?:setup|car|phone|mic|microphone|place|room))?(?: (?:here|now|please))?"
    private val ASK = Regex(
        "^(?:please |can you |could you |i want to |i'd like to |let'?s |go ahead and )*" +
            "(?:(?:re ?calibrate|calibrate|retune|tune)|(?:start|run|do|begin|open) $FILLER(?:wake )?calibration)" +
            " ?$FILLER(?:$NOUN)?$TAIL$",
    )
    private val NOUN_FIRST = Regex("^(?:start |run |do |begin )?$FILLER$NOUN calibration$TAIL$")

    /** [text] as the commands see it (any case and punctuation). */
    fun matches(text: String): Boolean {
        val s = SpokenText.norm(text)
        if (s.isEmpty() || !s.contains("wake") || s.split(' ').size > 9) return false
        return ASK.matches(s) || NOUN_FIRST.matches(s)
    }
}
